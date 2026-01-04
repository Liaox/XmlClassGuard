package com.kxyz.net;

import android.app.Application;
import android.content.Context;

import java.io.IOException;
import java.util.Set;

import okhttp3.Call;
import okhttp3.Response;

public class SafeOkhttpClient {
    //这里是使用的application的context，所以没泄漏。
    private static Application mApp;

    public static void init(Application application) {
        mApp = application;
    }

    public static Response execute(Call call) throws IOException {
        //判断是否需要执行网络。补充判断逻辑。
        boolean canExecute = true;
        if (mApp != null) {
            Set<String> urls = mApp.getSharedPreferences("netUrls", Context.MODE_PRIVATE).getStringSet("allowUrls", null);
            if (urls != null && call != null && !urls.contains(call.request().url().host())) {
                canExecute = false;
            }
        }
        if (!canExecute){
            throw new IOException("http can't execute");
        }
        if (call == null){
            throw new NullPointerException("call is null");
        }
        Response response = call.execute();
        return response;
    }
}
