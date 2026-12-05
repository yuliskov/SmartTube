package com.liskovsoft.smartyoutubetv2.tv.util;

import android.content.Context;

import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.Registry;
import com.bumptech.glide.annotation.GlideModule;
import com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory;
import com.bumptech.glide.integration.okhttp3.OkHttpUrlLoader;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.stream.HttpGlideUrlLoader;
import com.bumptech.glide.module.AppGlideModule;
import com.liskovsoft.sharedutils.okhttp.OkHttpDNSSelector;
import com.liskovsoft.sharedutils.prefs.GlobalPreferences;

import java.io.InputStream;

import okhttp3.OkHttpClient;

/**
 * https://bumptech.github.io/glide/doc/configuration.html#disk-cache<br/>
 * https://stackoverflow.com/questions/46108915/how-to-increase-the-cache-size-in-glide-android
 */
@GlideModule
public class GlideCachingModule extends AppGlideModule {
    private final static long CACHE_SIZE = 10 * 1024 * 1024; // 10 MB

    @Override
    public void registerComponents(Context context, Glide glide, Registry registry) {
        int dnsType = GlobalPreferences.instance(context).getPreferredDnsType();
        if (dnsType == GlobalPreferences.DNS_TYPE_IPV4 || dnsType == GlobalPreferences.DNS_TYPE_IPV6) {
            OkHttpDNSSelector.IPvMode mode = dnsType == GlobalPreferences.DNS_TYPE_IPV6
                    ? OkHttpDNSSelector.IPvMode.IPV6_FIRST : OkHttpDNSSelector.IPvMode.IPV4_FIRST;
            OkHttpClient client = new OkHttpClient.Builder().dns(new OkHttpDNSSelector(mode)).build();
            registry.replace(GlideUrl.class, InputStream.class, new OkHttpUrlLoader.Factory(client));
        } else {
            // The OkHttp integration registers a loader automatically. Keep the default for other modes.
            registry.replace(GlideUrl.class, InputStream.class, new HttpGlideUrlLoader.Factory());
        }
    }

    @Override
    public void applyOptions(Context context, GlideBuilder builder) {
        //if (MyApplication.from(context).isTest())
        //    return; // NOTE: StatFs will crash on robolectric.

        // Limit cache size
        builder.setDiskCache(new InternalCacheDiskCacheFactory(context, CACHE_SIZE));
    }
}
