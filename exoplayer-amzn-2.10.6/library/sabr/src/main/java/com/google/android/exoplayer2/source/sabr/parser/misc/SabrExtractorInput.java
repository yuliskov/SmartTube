package com.google.android.exoplayer2.source.sabr.parser.misc;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.extractor.ExtractorInput;
import com.google.android.exoplayer2.source.sabr.parser.SabrStream;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.PoTokenError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrReloadPlayerError;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrBackoffError;
import com.google.android.exoplayer2.source.sabr.parser.parts.MediaSegmentDataSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.MediaSegmentEndSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.MediaSegmentInitSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.PoTokenStatusSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.PoTokenStatusSabrPart.PoTokenStatus;
import com.google.android.exoplayer2.source.sabr.parser.parts.RefreshPlayerResponseSabrPart;
import com.google.android.exoplayer2.source.sabr.parser.parts.SabrPart;
import com.liskovsoft.sharedutils.mylogger.Log;

import java.io.EOFException;
import java.io.IOException;

public final class SabrExtractorInput implements ExtractorInput {
    private static final String TAG = SabrExtractorInput.class.getSimpleName();
    private static final boolean ALLOW_END_OF_INPUT = true;
    private static final int MIN_SWALLOW_BACKOFF_MS = 15_000; // 15 sec
    /**
     * Whether an init request's answer is read to its end, its connection kept for the next request, rather than cut at its init
     * segment (see fetchData): set by the app, null for never
     */
    private static volatile InitReadPolicy sInitReadPolicy;
    private final SabrStream sabrStream;
    private ExtractorInput input;
    private long position;
    private long startPosition;
    private int remaining;
    private MediaSegmentDataSabrPart data;
    /**
     * The init chunk's response was read up to the end of its init segment, or a video's up to the last segment it's read for (see
     * SabrStream#endResponseAfter): the rest isn't
     */
    private boolean isCut;
    /**
     * Each live segment is read from the response's start position (see startsNextFile)
     */
    private final boolean isLiveSegmentAFile;
    /**
     * Where the response's reading started: the position each live segment is read from
     */
    private long basePosition;
    /**
     * Of the response's last segment read, -1 for none yet
     */
    private long lastSequenceNumber = -1;
    /**
     * A media segment (not an init segment) came in the response
     */
    private boolean hasMedia;
    /**
     * The response was read to its end: told the stream once (see SabrStream#onResponseEnd), not at each read past it
     */
    private boolean isResponseEnded;
    /**
     * The init request's response being read gave its init segment: what follows is media (see fetchData)
     */
    private boolean hasInitSegment;
    /**
     * An init request's response was told, once it was read as far as it is (see #tellInitResponse)
     */
    private boolean isInitResponseTold;

    public SabrExtractorInput(SabrStream sabrStream) {
        this(sabrStream, false);
    }

    /**
     * @param isLiveSegmentAFile a live segment of the format is a whole file (its own header), as a live WebM segment is
     */
    public SabrExtractorInput(SabrStream sabrStream, boolean isLiveSegmentAFile) {
        this.sabrStream = sabrStream;
        this.isLiveSegmentAFile = isLiveSegmentAFile;
    }

    /** Should be called before passing the extractor to a handler */
    public void init(ExtractorInput input) {
        if (this.input == input) {
            return;
        }

        if (this.input != null) {
            // A seek cancelled the chunk before: its load ended without the input disposed (see ContainerMediaChunk#load). Its segment
            // reads the response it came from, through the chunk source's one data source, which now reads this one: read on, it
            // swallowed this response's first bytes, and its next part was read out of step ("Unknown part encountered" 95-786 ms after
            // a seek, V9H5DRS0, AYTTSQJK, FVNAAYZD). This response is read from its own start.
            Log.w(TAG, "A new response before the last was disposed (a seek?): the last one's segment is dropped");
            data = null;
            sabrStream.onNewResponse();
        }

        sabrStream.onResponseStart();
        this.input = input;
        position = input.getPosition();
        startPosition = position;
        basePosition = position;
        lastSequenceNumber = -1;
        remaining = C.LENGTH_UNSET;
        isCut = false;
        hasMedia = false;
        isResponseEnded = false;
        hasInitSegment = false;
        isInitResponseTold = false;
    }

    public void dispose() {
        if (data != null) {
            if (getAdvance() != data.contentLength) {
                //throw new IllegalStateException("The SABR read isn't finished yet");
                Log.e(TAG, "User doing seek? The SABR read isn't finished yet");
            }
        }

        startPosition = 0;
        input = null;
        data = null;
        isCut = false;
        position = C.POSITION_UNSET;
        lastSequenceNumber = -1;
        remaining = C.LENGTH_UNSET;
        hasMedia = false;
        isResponseEnded = false;
        hasInitSegment = false;
        isInitResponseTold = false;
    }

    /**
     * Of a live stream's init request whose response wasn't cut at an init segment (see fetchData): the extractor read a sample, so the
     * formats came, which is all the init chunk is for, and the rest of the response isn't read. A live init response carried 256 KB to
     * 15 MB of media, read to its end and thrown away (an init chunk keeps no samples): 4A6ZHHRE iWrLeJy02tk's 256 KB were the same
     * bytes as its first media chunk, itg2FAfLG1s's were 660 KB (VOD inits 1-15 KB), and 6BX0H5B1 vmODopn6HyE's 4K ones 6.5-15.3 MB in
     * 0.4-1.6 s of the start. Only once the response's NextRequestPolicy came: the next request sends its cookie, and its wait is
     * honoured as at the init segment's cut. Why the cut missed them is in the debug line of its parts (see tellInitResponse).
     * Called by the extractor's adapter after a read that gave a sample.
     *
     * @return whether the response ends here: the extractor's read is its end
     */
    public boolean endInitResponseAtSample() {
        if (isCut || !sabrStream.isInitRequest() || !sabrStream.isLive() || !sabrStream.hasResponsePolicy()) {
            return false;
        }

        tellInitResponse("read to its first sample, the rest skipped");
        isCut = true;
        data = null; // the rest of its segment isn't read
        maybeThrowBackoffRequested(); // its policy came already

        return true;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException, InterruptedException {
        return forward(length, newLength -> data.data.read(buffer, offset, newLength));
    }

    @Override
    public void readFully(byte[] buffer, int offset, int length) throws IOException, InterruptedException {
        readFully(buffer, offset, length, false);
    }

    @Override
    public boolean readFully(
            byte[] buffer,
            int offset,
            int length,
            boolean allowEndOfInput) throws IOException, InterruptedException {
        return forwardFully(length,
                (total, newLength) -> data.data.readFully(buffer, offset + total, newLength, ALLOW_END_OF_INPUT)
        );
    }

    @Override
    public int skip(int length) throws IOException, InterruptedException {
        return forward(length, newLength -> data.data.skip(newLength));
    }

    @Override
    public void skipFully(int length) throws IOException, InterruptedException {
        skipFully(length, false);
    }

    @Override
    public boolean skipFully(
            int length,
            boolean allowEndOfInput) throws IOException, InterruptedException {
        return forwardFully(length,
                (total, newLength) -> data.data.skipFully(newLength, ALLOW_END_OF_INPUT));
    }

    @Override
    public long getPosition() {
        return getPositionInt();
    }

    @Override
    public long getLength() {
        return remaining;
    }

    @Override
    public <E extends Throwable> void setRetryPosition(long p, E e) throws E {
        throwShouldNotBeCalled();
    }

    @Override
    public boolean peekFully(
            byte[] target,
            int offset,
            int length,
            boolean allowEndOfInput) {
        throwShouldNotBeCalled();
        return false;
    }

    @Override
    public void peekFully(
            byte[] target,
            int offset,
            int length) {
        throwShouldNotBeCalled();
    }

    @Override
    public boolean advancePeekPosition(
            int length,
            boolean allowEndOfInput) {
        throwShouldNotBeCalled();
        return false;
    }

    @Override
    public void advancePeekPosition(int length) {
        throwShouldNotBeCalled();
    }

    @Override
    public void resetPeekPosition() {
        throwShouldNotBeCalled();
    }

    @Override
    public long getPeekPosition() {
        throwShouldNotBeCalled();
        return -1;
    }

    private void fetchData() {
        while (true) {
            if (data != null) {
                long advance = getAdvance();
                int length = data.contentLength;
                if (advance < length) {
                    break;
                } else if (advance == length) {
                    data = null;
                } else {
                    throwChunkBoundaryExceeded();
                }
            }

            if (isCut) {
                break;
            }

            SabrPart sabrPart = sabrStream.parse(input);

            // FIX: the init chunk's request is answered with the init segment, then a whole media segment (several MB in 4K).
            // Read to the end, it was thrown away and only then asked for again by the first media chunk: the video started
            // seconds later. Everything the next request needs (the cookie, the formats) comes before the init segment.
            // Not on a path whose new connections are slow (see setInitReadPolicy): HTTP/1.1 drops the connection of an answer cut, and
            // the first media chunk paid a new one, 2-7 s on two Shields' paths (23 starts of Z6EFKABX, PEXG2QKG and others). The rest
            // of the answer is one segment, read on the connection there already. Cut at its header when it's too big for that: MVA33YD6,
            // one connect of 5.8 s, then eight starts read 316 KB-2.0 MB in 2.7-16.6 s to throw away, on a 1 Mbps line whose next
            // connects took 0.1-2 s.
            boolean isAfterInitSegment = sabrPart instanceof MediaSegmentEndSabrPart && ((MediaSegmentEndSabrPart) sabrPart).isInitSegment;

            if (isAfterInitSegment && sabrStream.isInitRequest()) {
                hasInitSegment = true;
            }

            if (sabrStream.isInitRequest() && (isAfterInitSegment && !isInitReadToEnd(C.LENGTH_UNSET)
                    || hasInitSegment && sabrPart instanceof MediaSegmentInitSabrPart
                    && !((MediaSegmentInitSabrPart) sabrPart).isInitSegment
                    && !isInitReadToEnd(((MediaSegmentInitSabrPart) sabrPart).contentLength))) {
                tellInitResponse("read to its init segment, the rest skipped");
                isCut = true;
                maybeThrowBackoffRequested(); // its policy came before the init segment
                break;
            }

            // The next segment comes from another response, asked for at the same time (see SabrStream#endResponseAfter)
            if (sabrPart instanceof MediaSegmentEndSabrPart && !((MediaSegmentEndSabrPart) sabrPart).isInitSegment
                    && ((MediaSegmentEndSabrPart) sabrPart).sequenceNumber == sabrStream.getResponseLastSequenceNumber()) {
                Log.d(TAG, "Response read to segment %s, the rest skipped", ((MediaSegmentEndSabrPart) sabrPart).sequenceNumber);
                isCut = true;
                maybeThrowBackoffRequested();
                maybeThrowAttestationPending();
                break;
            }

            if (sabrPart == null) {
                if (sabrStream.isInitRequest()) {
                    tellInitResponse("read to its end"); // not cut (see endInitResponseAtSample)
                }

                maybeThrowBackoffRequested();
                maybeThrowAttestationPending();
                break;
            }

            // Debug
            //if (sabrPart instanceof MediaSegmentDataSabrPart) {
            //    MediaSegmentDataSabrPart data = (MediaSegmentDataSabrPart) sabrPart;
            //    Log.e(TAG, "Consumed contentLength: " + data.contentLength);
            //    data.data.skipFully(data.contentLength);
            //    continue;
            //}

            if (sabrPart instanceof MediaSegmentDataSabrPart) {
                data = (MediaSegmentDataSabrPart) sabrPart;

                if (startsNextFile(data)) {
                    position = basePosition;
                }

                lastSequenceNumber = data.sequenceNumber;
                startPosition = position;
                hasMedia |= !data.isInitSegment;
                break;
            }

            // The server won't send any media until the player response is reloaded.
            // Ignoring this part leads to the endless init chunk loading loop.
            if (sabrPart instanceof RefreshPlayerResponseSabrPart) {
                throwPlayerResponseReloadRequested((RefreshPlayerResponseSabrPart) sabrPart);
            }

            // The server won't send media past its grace period (about a minute) with this poToken.
            // Ignoring this part stalls the playback there, at the same position after every reload.
            if (sabrPart instanceof PoTokenStatusSabrPart) {
                throwIfAttestationRequired((PoTokenStatusSabrPart) sabrPart);
            }
        }
    }

    /**
     * A live segment after the response's first: read from the response's start position, as DASH reads each from its own file's.
     * A live WebM segment has its own EBML header and Segment: read on from the first's end, the extractor refused the second Segment
     * (Multiple Segment elements not supported), the chunk ended with its first segment and the rest of the response was thrown away,
     * then asked for again. On 2026-11-15, 5 of a 4K stream's responses after each start or seek: ~3 MB thrown away each.
     */
    private boolean startsNextFile(MediaSegmentDataSabrPart part) {
        return isLiveSegmentAFile && sabrStream.isLive() && !part.isInitSegment
                && lastSequenceNumber != -1 && part.sequenceNumber != lastSequenceNumber;
    }

    /**
     * A debug line of an init request's response, once read as far as it is: how it ended, its bytes read and its parts (see
     * SabrStream#getInitResponseParts). Live init responses carried media past where the cut should be (see endInitResponseAtSample),
     * and nothing told whether they had an init segment, or what came before it.
     */
    private void tellInitResponse(String howEnded) {
        if (isInitResponseTold) {
            return;
        }

        isInitResponseTold = true;
        Log.d(TAG, "Init response %s: %s bytes, parts: %s", howEnded, input != null ? input.getPosition() - basePosition : -1,
                sabrStream.getInitResponseParts());
    }

    private interface ForwardCallback {
        int forward(int newLength) throws IOException, InterruptedException;
    }

    private int forward(int length, ForwardCallback callback) throws IOException, InterruptedException {
        if (remaining == 0) {
            return C.RESULT_END_OF_INPUT;
        }

        if (remaining != C.LENGTH_UNSET) {
            length = Math.min(length, remaining);
        }

        int result = forwardReal(length, callback);

        if (remaining != C.LENGTH_UNSET && result > 0) {
            remaining -= result;
        }

        return result;
    }

    private int forwardReal(int length, ForwardCallback callback) throws IOException, InterruptedException {
        int result = C.RESULT_END_OF_INPUT;

        fetchData();

        if (data == null) {
            return result;
        }

        int newLength = Math.min(getRemaining(), length);
        result = callback.forward(newLength);

        if (result > 0) {
            position += result;
        }

        return result;
    }

    private interface ForwardFullyCallback {
        boolean forwardFully(int total, int newLength) throws IOException, InterruptedException;
    }

    private boolean forwardFully(int length, ForwardFullyCallback callback) throws IOException, InterruptedException {
        boolean exceeded = remaining != C.LENGTH_UNSET && length > remaining;

        if (exceeded) {
            throwChunkBoundaryExceeded();
        }

        if (remaining != C.LENGTH_UNSET) {
            length = Math.min(length, remaining);
        }

        boolean result = forwardFullyReal(length, callback);

        if (remaining != C.LENGTH_UNSET) {
            remaining -= length;
        }

        return result;
    }

    private boolean forwardFullyReal(int length, ForwardFullyCallback callback) throws IOException, InterruptedException {
        boolean result = false;
        int total = 0;

        while (true) {
            fetchData();

            if (data == null) {
                if (total > 0) {
                    throwEOFException();
                }

                break;
            }

            int newLength = Math.min(getRemaining(), length - total);
            result = callback.forwardFully(total, newLength);

            if (!result) {
                throwEOFException();
            }

            position += newLength;

            if (newLength == length - total) {
                break;
            }

            total += newLength;

            Log.e(TAG, "Continue forwardFully: total=%s, length=%s", total, length - total);
        }

        return result;
    }

    private long getPositionInt() {
        return position;
    }

    private int getRemaining() {
        return data.contentLength - (int) getAdvance();
    }

    private long getAdvance() {
        return position - startPosition;
    }

    /**
     * Whether an init request's answer is read to its end (see fetchData)
     */
    public interface InitReadPolicy {
        /**
         * @param mediaBytes of the media segment after its init segment, C.LENGTH_UNSET while its header hasn't come
         */
        boolean isReadToEnd(long mediaBytes);
    }

    /**
     * @param policy null: cut at the init segment always
     */
    public static void setInitReadPolicy(InitReadPolicy policy) {
        sInitReadPolicy = policy;
    }

    private static boolean isInitReadToEnd(long mediaBytes) {
        InitReadPolicy policy = sInitReadPolicy;

        return policy != null && policy.isReadToEnd(mediaBytes);
    }

    private static void throwEOFException() throws EOFException {
        String msg = "EOF should never happened when reading SABR part";
        Log.e(TAG, msg);
        throw new EOFException(msg);
    }

    private static void throwShouldNotBeCalled() {
        String msg = "The peek methods shouldn't be called in SABR extractor";
        Log.e(TAG, msg);
        throw new UnsupportedOperationException(msg);
    }

    private static void throwChunkBoundaryExceeded() {
        String msg = "SABR chunk boundary exceeded";
        Log.e(TAG, msg);
        throw new IllegalStateException(msg);
    }

    private static void throwPlayerResponseReloadRequested(RefreshPlayerResponseSabrPart sabrPart) {
        throw new SabrReloadPlayerError(sabrPart.reloadPlaybackToken);
    }

    /**
     * The stream ended. If the server told us to back off, honor it instead of re-requesting immediately - otherwise we burn exactly
     * the waiting period the server asked for.
     */
    private void maybeThrowBackoffRequested() {
        int backoffMs = sabrStream.getBackoffTimeMs();

        if (backoffMs > MIN_SWALLOW_BACKOFF_MS) {
            throwBackoffRequested(backoffMs);
        }
    }

    private static void throwBackoffRequested(int backoffMs) {
        throw new SabrBackoffError(backoffMs);
    }

    /**
     * The response ended. Past its grace period with the poToken's attestation pending, the server answers each request with no
     * media, and the player stalled there for good (see SabrStream#onResponseEnd). The init chunk's response, cut at its init
     * segment, isn't one: it's ended before it ends.
     */
    private void maybeThrowAttestationPending() {
        if (isResponseEnded || sabrStream.isInitRequest()) {
            return;
        }

        isResponseEnded = true;
        PoTokenStatus status = sabrStream.onResponseEnd(hasMedia);

        if (status != null) {
            throw new PoTokenError(status);
        }
    }

    private static void throwIfAttestationRequired(PoTokenStatusSabrPart sabrPart) {
        if (sabrPart.status == PoTokenStatus.INVALID || sabrPart.status == PoTokenStatus.MISSING) {
            throw new PoTokenError(sabrPart.status);
        }
    }
}
