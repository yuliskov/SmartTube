package com.google.android.exoplayer2.source.sabr;

import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.sabr.parser.ump.UMPPartId;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.FormatInitializationMetadata;
import com.google.android.exoplayer2.source.sabr.protos.videostreaming.MediaHeader;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource.HttpDataSourceException;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.google.android.exoplayer2.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A segment as the answer to the player's request for it, but read by its format's direct URL (see SabrDirectUrls), piece after piece,
 * each from the server that has it first (see SabrCacheWarmer): a SABR answer comes from one server, and stops at the first block that
 * one doesn't have. Of a video both servers were slow with, a first segment of 11 blocks was whole on one of them after 26.6 s, and each
 * of its blocks on either after 4.9 s (pgb0ya5O_qU, 2026-12-23). The bytes are the same as a SABR answer's: the media parts of a segment
 * are its part of the file.
 */
final class SabrDirectSegment implements DataSource {
    private static final String TAG = SabrDirectSegment.class.getSimpleName();
    /**
     * How often the rest of a piece is asked for again when it breaks off
     */
    private static final int MAX_BREAKS = 3;
    /**
     * A piece crawls when it brings less than CRAWL_BYTES (8 Mbit/s) in CRAWL_WINDOW_MS: what a server has comes at hundreds. Another
     * server's is taken then, if it has it too: one's connections stood still or trickled for up to 9 s now and then, while the other had
     * the same blocks (3 of 31 starts, 2026-12-24).
     */
    @VisibleForTesting
    static final long CRAWL_WINDOW_MS = 1_000;
    private static final int CRAWL_BYTES = 1_000_000;
    /**
     * So often a segment at most: on a slow connection, each server's crawls
     */
    private static final int MAX_CRAWLS = 2;
    private final DataSource.Factory dataSourceFactory;
    private final Pieces pieces;
    private final MediaHeader header;
    private final long endOffset;
    @Nullable private TransferListener transferListener;
    /**
     * In the file, of the next byte
     */
    private long offset;
    /**
     * What's to be read before it: parts without media, and the start of one with
     */
    private byte[] prefix;
    private int prefixPosition;
    /**
     * Where the media part being read ends in the file
     */
    private long partEndOffset;
    /**
     * Null while none is open, and where it ends: before its part does, when that's the rest of one that broke off
     */
    @Nullable private DataSource piece;
    private long pieceEndOffset;
    /**
     * What the open one was asked for as
     */
    @Nullable private Piece found;
    private long windowStartMs;
    private int windowBytes;
    @Nullable private Uri uri;
    private int breakCount;
    private int crawlCount;
    private boolean isEnded;

    /**
     * Where the file's bytes are
     */
    interface Pieces {
        /**
         * Waits till a server has the byte
         *
         * @param endOffset of what's needed
         * @return null when none has it in time
         */
        @Nullable
        Piece await(long offset, long endOffset) throws InterruptedException;

        /**
         * Whether another server than the piece's has the byte
         */
        default boolean isElsewhere(Piece piece, long offset) {
            return false;
        }

        /**
         * It broke off: another server's is given from then on, where one has it
         */
        default void onBroken(Piece piece) {
        }

        /**
         * A server has the segment's pieces, and they couldn't be read
         *
         * @param startOffset the segment's
         */
        default void onFailed(long startOffset) {
        }
    }

    static final class Piece {
        final String url;
        final long endOffset;

        Piece(String url, long endOffset) {
            this.url = url;
            this.endOffset = endOffset;
        }
    }

    /**
     * @param header the segment's: its number, times and format
     * @param offset where it is in the file
     */
    SabrDirectSegment(DataSource.Factory dataSourceFactory, Pieces pieces, MediaHeader header, long offset, long size) {
        this.dataSourceFactory = dataSourceFactory;
        this.pieces = pieces;
        this.header = header.toBuilder().setHeaderId(0).setStartRange(offset).setContentLength(size).build();
        this.offset = offset;
        this.endOffset = offset + size;
        prefix = encode(UMPPartId.MEDIA_HEADER, this.header.toByteArray());
    }

    /**
     * The init segment with the index after it, as the answer to an init request: the format's metadata comes first
     *
     * @param metadata how the server's own names the format, and its length
     */
    SabrDirectSegment(DataSource.Factory dataSourceFactory, Pieces pieces, FormatInitializationMetadata metadata, long size) {
        this(dataSourceFactory, pieces, MediaHeader.newBuilder().setItag(metadata.getFormatId().getItag())
                .setLmt(metadata.getFormatId().getLastModified()).setFormatId(metadata.getFormatId()).setIsInitSeg(true).build(), 0, size);
        ByteArrayOutputStream parts = new ByteArrayOutputStream();
        write(parts, encode(UMPPartId.FORMAT_INITIALIZATION_METADATA, metadata.toByteArray()));
        write(parts, prefix);
        prefix = parts.toByteArray();
    }

    @Override
    public void addTransferListener(TransferListener transferListener) {
        this.transferListener = transferListener;
    }

    @Override
    public long open(DataSpec dataSpec) {
        uri = dataSpec.uri;
        Log.d(TAG, describe() + " is read piece by piece");

        return C.LENGTH_UNSET;
    }

    @Override
    public int read(byte[] buffer, int offset, int readLength) throws IOException {
        if (readLength == 0) {
            return 0;
        }

        while (true) {
            if (prefixPosition < prefix.length) {
                int count = Math.min(readLength, prefix.length - prefixPosition);
                System.arraycopy(prefix, prefixPosition, buffer, offset, count);
                prefixPosition += count;

                return count;
            }

            if (this.offset == endOffset) {
                if (isEnded) {
                    return C.RESULT_END_OF_INPUT;
                }

                isEnded = true;
                setPrefix(encode(UMPPartId.MEDIA_END, new byte[] {0}));
                continue;
            }

            try {
                if (piece == null) {
                    openPiece();
                    continue; // a new part begins
                }

                int count = piece.read(buffer, offset, (int) Math.min(readLength, pieceEndOffset - this.offset));

                if (count == C.RESULT_END_OF_INPUT) {
                    throw new IOException("ended early");
                }

                this.offset += count;

                if (this.offset == pieceEndOffset) {
                    closePiece();
                } else if (isCrawling(count) && crawlCount < MAX_CRAWLS && pieces.isElsewhere(found, this.offset)) {
                    crawlCount++;
                    Log.w(TAG, describe() + ", a piece crawls (" + getHost() + "): the rest is another server's");
                    pieces.onBroken(found);
                    closePiece();
                }

                return count;
            } catch (IOException e) {
                boolean isThere = piece != null;
                closePiece();

                if (Thread.currentThread().isInterrupted() || !isThere) {
                    throw e;
                }

                pieces.onBroken(found);

                if (++breakCount > MAX_BREAKS) {
                    pieces.onFailed(header.getStartRange());
                    throw createError(withHost(e));
                }

                Log.w(TAG, describe() + ", a piece: " + withHost(e));
            }
        }
    }

    /**
     * Its media part, or the rest of the one it broke off in
     */
    private void openPiece() throws IOException {
        boolean isRest = offset < partEndOffset;

        try {
            found = pieces.await(offset, isRest ? partEndOffset : endOffset);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Canceled while waiting for a piece");
        }

        if (found == null) {
            throw createError("a piece didn't come (" + getHost() + ")");
        }

        DataSource dataSource = dataSourceFactory.createDataSource();

        if (transferListener != null) {
            dataSource.addTransferListener(transferListener);
        }

        piece = dataSource;
        pieceEndOffset = found.endOffset;
        uri = Uri.parse(found.url);
        dataSource.open(new DataSpec(Uri.parse(found.url + "&range=" + offset + "-" + (pieceEndOffset - 1))));
        windowStartMs = SystemClock.elapsedRealtime();
        windowBytes = 0;

        if (!isRest) {
            partEndOffset = pieceEndOffset;
            setPrefix(encodeMediaStart(partEndOffset - offset));
        }
    }

    /**
     * @param count of its bytes, read now
     */
    private boolean isCrawling(int count) {
        windowBytes += count;
        long nowMs = SystemClock.elapsedRealtime();

        if (nowMs - windowStartMs < CRAWL_WINDOW_MS) {
            return false;
        }

        boolean isCrawling = windowBytes < CRAWL_BYTES * (nowMs - windowStartMs) / 1_000;
        windowStartMs = nowMs;
        windowBytes = 0;

        return isCrawling;
    }

    /**
     * As a broken connection's: the answer isn't a whole one with no media, which would be the track's end (see
     * DefaultSabrChunkSource#maybeEndTrack). Without its cause: a piece that timed out or was refused says nothing of the server the SABR
     * requests go to, nor of their session.
     */
    private IOException createError(String reason) {
        String message = describe() + ": " + reason;

        return new HttpDataSourceException(message, new IOException(message), new DataSpec(uri), HttpDataSourceException.TYPE_READ);
    }

    private void closePiece() {
        if (piece != null) {
            try {
                piece.close();
            } catch (IOException ignored) {
                // read already, or it broke off
            }

            piece = null;
        }
    }

    @Nullable
    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return Collections.emptyMap();
    }

    @Override
    public void close() {
        closePiece();
    }

    private String describe() {
        return (header.getIsInitSeg() ? "Init segment" : "Segment " + header.getSequenceNumber()) + " of " + header.getItag();
    }

    private void setPrefix(byte[] prefix) {
        this.prefix = prefix;
        prefixPosition = 0;
    }

    /**
     * By its cause: a failed connection's own message has the whole URL
     */
    private String withHost(IOException e) {
        return (e.getCause() != null ? e.getCause() : e) + " (" + getHost() + ")";
    }

    /**
     * Of the server asked last
     */
    @Nullable
    private String getHost() {
        return uri != null ? uri.getHost() : null;
    }

    /**
     * What a media part begins with: its id, its size and its header's id
     */
    private static byte[] encodeMediaStart(long mediaBytes) {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        writeVarInt(result, UMPPartId.MEDIA);
        writeVarInt(result, 1 + mediaBytes);
        result.write(0);

        return result.toByteArray();
    }

    private static byte[] encode(int partId, byte[] payload) {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        writeVarInt(result, partId);
        writeVarInt(result, payload.length);
        write(result, payload);

        return result.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }

    /**
     * As UMPDecoder reads it: how many bytes it has is in its first one's upper bits
     */
    @VisibleForTesting
    static void writeVarInt(ByteArrayOutputStream out, long value) {
        int size = value < 1 << 7 ? 1 : value < 1 << 14 ? 2 : value < 1 << 21 ? 3 : value < 1 << 28 ? 4 : 5;

        if (size == 5) {
            out.write(0xF0);
        } else {
            int bits = 8 - size;
            out.write((int) (value & (1 << bits) - 1) | 0xFF << bits + 1 & 0xFF);
            value >>= bits;
        }

        for (int i = 1; i < size; i++) {
            out.write((int) (value & 0xFF));
            value >>= 8;
        }
    }
}
