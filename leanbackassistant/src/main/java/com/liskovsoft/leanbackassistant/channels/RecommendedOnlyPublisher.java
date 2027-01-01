package com.liskovsoft.leanbackassistant.channels;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.Build.VERSION;
import androidx.annotation.WorkerThread;
import com.liskovsoft.leanbackassistant.R;
import com.liskovsoft.leanbackassistant.utils.AppUtil;
import com.liskovsoft.mediaserviceinterfaces.ServiceManager;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Explicit opt-in standard PreviewProgram publication for compatible third-party TV launchers. */
public final class RecommendedOnlyPublisher {
    private static final String TAG="RecommendedOnlyPublisher";
    private static final String KEY="recommended_channel_id", INTERNAL="3";
    // Reuse the app's existing GlobalPreferences storage. Keeping these
    // feature-specific accessors here avoids a SharedModules change.
    private static final String OPT_IN="enable_recommendations_only_channel";
    private static final String MANAGED="recommendations_only_channel_managed";
    private static final Object LOCK=new Object();
    private static final AtomicLong REVISION=new AtomicLong();
    private static final String[] CHANNEL_FIELDS={"_id","package_name","type","internal_provider_id","system_channel_key","searchable"};
    private RecommendedOnlyPublisher(){}

    public static boolean isOptedIn(Context context){
        return GlobalPreferences.instance(context).getBoolean(OPT_IN,false);
    }

    public static void setOptedIn(Context context,boolean enabled){
        GlobalPreferences.instance(context).putBoolean(OPT_IN,enabled);
        preferenceChanged(context);
    }

    /** Preserve the ordinary master switch path when this feature is not in use. */
    public static void channelsServiceChanged(Context context){
        GlobalPreferences p=GlobalPreferences.instance(context);
        if(p.getBoolean(OPT_IN,false)||p.getBoolean(MANAGED,false)){
            preferenceChanged(context);
        }else if(p.isChannelsServiceEnabled()){
            UpdateChannelsWorker.schedule(context);
        }else{
            UpdateChannelsWorker.cancel(context);
        }
    }

    public static boolean canUseProvider(Context context){
        if(context==null||VERSION.SDK_INT<26)return false;
        try{return context.getPackageManager().resolveContentProvider("android.media.tv",0)!=null;}catch(RuntimeException refused){return false;}
    }
    private static boolean enabled(Context context){
        GlobalPreferences p=GlobalPreferences.instance(context);
        return RecommendedPreviewRules.enabled(p.isChannelsServiceEnabled(),p.getBoolean(OPT_IN,false),VERSION.SDK_INT,canUseProvider(context));
    }

    /** App-owned startup/refresh only; never expand the legacy exported receiver's scope. */
    public static boolean scheduleIfEnabled(Context context){
        if(context==null)return false;
        Context app=context.getApplicationContext();
        if(!enabled(app))return false;
        UpdateChannelsWorker.schedule(app);return true;
    }

    /** Existing settings UI calls once. No new repeating job. */
    public static void preferenceChanged(Context context){
        Context app=context.getApplicationContext();
        long revision=REVISION.incrementAndGet();
        RxHelper.execute(RxHelper.fromRunnable(()->{
            synchronized(LOCK){
                if(REVISION.get()!=revision)return;
                GlobalPreferences p=GlobalPreferences.instance(app);
                if(!enabled(app)){
                    // On a normally supported launcher, leave its existing ordinary channel alone.
                    boolean normal=p.isChannelsServiceEnabled()&&Helpers.isATVChannelsSupported(app)&&!p.getBoolean(OPT_IN,false);
                    if(p.getBoolean(MANAGED,false)&&!normal&&canUseProvider(app)){
                        if(clearOwned(app))p.putBoolean(MANAGED,false);
                    }else if(normal){
                        p.putBoolean(MANAGED,false);
                        UpdateChannelsWorker.schedule(app);
                    }
                    if(!p.isChannelsServiceEnabled()||(!Helpers.isATVChannelsSupported(app)&&!Helpers.isATVRecommendationsSupported(app)))
                        UpdateChannelsWorker.cancel(app);
                }else UpdateChannelsWorker.schedule(app);
            }
        }));
    }

    /** Account switch invalidates any in-flight result and clears the previous account's opted-in rows. */
    public static boolean accountChanged(Context context){
        Context app=context.getApplicationContext();
        GlobalPreferences p=GlobalPreferences.instance(app);
        if(!p.getBoolean(OPT_IN,false))return false;
        long revision=REVISION.incrementAndGet();
        RxHelper.execute(RxHelper.fromRunnable(()->{
            synchronized(LOCK){
                if(REVISION.get()!=revision||!enabled(app))return;
                if(p.getBoolean(MANAGED,false)&&!clearOwned(app))return;
                p.putBoolean(MANAGED,false);
                UpdateChannelsWorker.schedule(app);
            }
        }));
        return true;
    }

    @WorkerThread public static void refresh(Context context){
        Context app=context.getApplicationContext();
        if(!enabled(app))return;
        long revision=REVISION.get();
        ServiceManager service=YouTubeServiceManager.instance();
        Account account=service.getSignInService().getSelectedAccount();
        List<RecommendedPreviewRules.Card> cards;
        try{
            // Same recommendation source used by ClipService, no continuation/history/subscription.
            MediaGroup group=service.getContentService().getRecommended();
            List<MediaItem> source=group==null?null:group.getMediaItems();
            List<RecommendedPreviewRules.Card> candidates=new ArrayList<>();
            if(source!=null)for(MediaItem item:source){
                if(item!=null&&!item.isLive()&&!item.isUpcoming()&&item.getVideoId()!=null)
                    candidates.add(RecommendedPreviewRules.parse("https://www.youtube.com/watch?v="+item.getVideoId(),
                            item.getTitle(),item.getCardImageUrl(),item.getDurationMs()));
            }
            cards=RecommendedPreviewRules.fiveOrFour(candidates);
        }catch(RuntimeException unavailable){Log.w(TAG,"Recommendation source unavailable");cards=new ArrayList<>();}
        synchronized(LOCK){
            if(!current(app,service,account,revision))return;
            GlobalPreferences p=GlobalPreferences.instance(app);
            if(cards.size()<4){
                if(p.getBoolean(MANAGED,false)&&clearOwned(app))p.putBoolean(MANAGED,false);
                return;
            }
            publish(app,service,account,revision,cards,p);
        }
    }

    private static boolean current(Context app,ServiceManager s,Account account,long revision){
        return REVISION.get()==revision&&enabled(app)&&account==s.getSignInService().getSelectedAccount();
    }

    private static void publish(Context app,ServiceManager s,Account account,long revision,List<RecommendedPreviewRules.Card> cards,GlobalPreferences p){
        ContentResolver r=app.getContentResolver();Uri channel=null;boolean committed=false,touched=false;
        try{
            channel=findOwned(app);
            if(!current(app,s,account,revision))return;
            if(channel==null){
                ContentValues v=new ContentValues();
                v.put(TvContract.Channels.COLUMN_TYPE,TvContract.Channels.TYPE_PREVIEW);
                v.put(TvContract.Channels.COLUMN_DISPLAY_NAME,app.getString(R.string.recommended));
                v.put("system_channel_key",KEY);
                v.put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID,INTERNAL);
                v.put(TvContract.Channels.COLUMN_INPUT_ID,TvContract.buildInputId(new ComponentName(app,ChannelsProvider.class)));
                v.put(TvContract.Channels.COLUMN_SEARCHABLE,1);
                channel=r.insert(TvContract.Channels.CONTENT_URI,v);
                touched=channel!=null;
            }
            long id=verifiedOwnChannel(app,channel);
            if(id<=0)return;
            if(!current(app,s,account,revision))return;
            p.putBoolean(MANAGED,true);touched=true;
            ContentValues searchable=new ContentValues();searchable.put(TvContract.Channels.COLUMN_SEARCHABLE,1);
            r.update(channel,searchable,null,null);
            if(!verifiedSearchableChannel(app,channel)||!current(app,s,account,revision))return;
            // Delete only programs of the verified exact own recommendation channel.
            r.delete(TvContract.buildPreviewProgramsUriForChannel(id),null,null);
            int confirmed=0;
            for(RecommendedPreviewRules.Card card:cards){
                if(!current(app,s,account,revision))return;
                String url="https://www.youtube.com/watch?v="+card.id;
                Intent intent=AppUtil.getInstance(app).createAppIntent(url);
                if(intent==null||intent.getComponent()==null||!app.getPackageName().equals(intent.getComponent().getPackageName())||!Intent.ACTION_VIEW.equals(intent.getAction())||!url.equals(intent.getDataString()))return;
                ContentValues v=new ContentValues();
                v.put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID,id);
                v.put(TvContract.PreviewPrograms.COLUMN_TITLE,card.title);
                v.put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI,card.thumbnail);
                v.put(TvContract.PreviewPrograms.COLUMN_TYPE,TvContract.PreviewPrograms.TYPE_CLIP);
                v.put(TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID,card.id);
                v.put(TvContract.PreviewPrograms.COLUMN_SEARCHABLE,1);
                if(card.duration>0)v.put(TvContract.PreviewPrograms.COLUMN_DURATION_MILLIS,card.duration);
                v.put(TvContract.PreviewPrograms.COLUMN_INTENT_URI,intent.toUri(Intent.URI_INTENT_SCHEME));
                Uri inserted=r.insert(TvContract.PreviewPrograms.CONTENT_URI,v);
                if(!verifiedOwnProgram(app,inserted,id))return;
                confirmed++;
            }
            committed=confirmed==cards.size()&&countOwnSearchablePrograms(app,id)==confirmed&&current(app,s,account,revision);
            if(committed)Log.d(TAG,"Published recommendations count: %s",confirmed);
        }catch(RuntimeException refused){Log.w(TAG,"TV recommendation publication unavailable");}
        finally{
            // If opted-in refresh fails/changes account, never leave stale/partial own rows.
            if(!committed&&touched&&channel!=null&&verifiedOwnChannel(app,channel)>0){
                if(clearOwned(app))p.putBoolean(MANAGED,false);
            }
        }
    }

    private static Uri findOwned(Context app){
        Uri result=null;
        Uri uri=TvContract.Channels.CONTENT_URI.buildUpon().appendQueryParameter("package",app.getPackageName()).build();
        try(Cursor c=app.getContentResolver().query(uri,CHANNEL_FIELDS,null,null,null)){
            if(c==null)throw new IllegalStateException();int n=0;
            while(c.moveToNext()){
                if(++n>128)throw new IllegalStateException();
                int match=RecommendedPreviewRules.ownership(app.getPackageName(),c.getString(1),c.getString(2),c.getString(3),c.getString(4));
                if(match<0)throw new IllegalStateException();
                if(match==1){
                    if(result!=null||c.isNull(0)||c.getLong(0)<=0)throw new IllegalStateException();
                    result=TvContract.buildChannelUri(c.getLong(0));
                }
            }
        }
        return result;
    }

    private static long verifiedOwnChannel(Context app,Uri uri){
        if(!exactUri(uri,"channel"))return -1;
        try(Cursor c=app.getContentResolver().query(uri,CHANNEL_FIELDS,null,null,null)){
            if(c==null||!c.moveToFirst()||c.isNull(0)||c.getLong(0)!=ContentUris.parseId(uri)||RecommendedPreviewRules.ownership(app.getPackageName(),c.getString(1),c.getString(2),c.getString(3),c.getString(4))!=1)return -1;
            long id=c.getLong(0);return c.moveToNext()?-1:id;
        }catch(RuntimeException ignored){return -1;}
    }
    private static boolean verifiedOwnProgram(Context app,Uri uri,long channel){
        if(!exactUri(uri,"preview_program"))return false;
        try(Cursor c=app.getContentResolver().query(uri,new String[]{"_id",TvContract.PreviewPrograms.COLUMN_PACKAGE_NAME,TvContract.PreviewPrograms.COLUMN_CHANNEL_ID,TvContract.PreviewPrograms.COLUMN_SEARCHABLE},null,null,null)){
            return c!=null&&c.moveToFirst()&&!c.isNull(0)&&c.getLong(0)==ContentUris.parseId(uri)&&app.getPackageName().equals(c.getString(1))&&!c.isNull(2)&&c.getLong(2)==channel&&!c.isNull(3)&&c.getInt(3)==1&&!c.moveToNext();
        }catch(RuntimeException ignored){return false;}
    }
    private static boolean verifiedSearchableChannel(Context app,Uri uri){
        if(!exactUri(uri,"channel"))return false;
        try(Cursor c=app.getContentResolver().query(uri,CHANNEL_FIELDS,null,null,null)){
            return c!=null&&c.moveToFirst()&&!c.isNull(0)&&c.getLong(0)==ContentUris.parseId(uri)&&RecommendedPreviewRules.ownership(app.getPackageName(),c.getString(1),c.getString(2),c.getString(3),c.getString(4))==1&&!c.isNull(5)&&c.getInt(5)==1&&!c.moveToNext();
        }catch(RuntimeException ignored){return false;}
    }
    private static int countOwnSearchablePrograms(Context app,long channel){
        Uri q=TvContract.buildPreviewProgramsUriForChannel(channel).buildUpon().appendQueryParameter("package",app.getPackageName()).build();
        try(Cursor c=app.getContentResolver().query(q,new String[]{"package_name","channel_id","searchable"},null,null,null)){
            if(c==null)return -1;int count=0,n=0;
            while(c.moveToNext()){
                if(++n>128)return -1;
                if(app.getPackageName().equals(c.getString(0))&&c.getLong(1)==channel){
                    if(c.isNull(2)||c.getInt(2)!=1)return -1;
                    count++;
                }
            }
            return count;
        }catch(RuntimeException ignored){return -1;}
    }
    private static boolean clearOwned(Context app){
        try{
            Uri uri=findOwned(app);
            if(uri==null)return true;
            if(verifiedOwnChannel(app,uri)<=0)return false;
            app.getContentResolver().delete(uri,null,null);
            return findOwned(app)==null;
        }catch(RuntimeException ignored){Log.w(TAG,"TV recommendation cleanup unavailable");return false;}
    }
    private static boolean exactUri(Uri uri,String path){
        if(uri==null||!"content".equals(uri.getScheme())||!"android.media.tv".equals(uri.getAuthority())||uri.getQuery()!=null||uri.getFragment()!=null)return false;
        List<String> s=uri.getPathSegments();
        return s.size()==2&&path.equals(s.get(0))&&s.get(1).matches("[1-9][0-9]{0,18}");
    }
}
