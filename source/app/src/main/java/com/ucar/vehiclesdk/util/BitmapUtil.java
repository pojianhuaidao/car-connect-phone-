package com.ucar.vehiclesdk.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 遮蔽 SDK 自带的同名类（classpath shadowing，2026-10-25 修复）。
 *
 * <p><b>背景</b>：SDK 的原始 BitmapUtil 在 {@code UCarConnectProxy$2.receivedClientHello}
 * 里被调用 {@code decodeResource(mContext, com.ucar.sdk.R.drawable.ucar)}，取出的图标经
 * {@code Bitmap.compress} 编码。本工程只注入 SDK dex、不合并 SDK 资源，该资源 id 永远
 * 解析不到，{@code BitmapFactory.decodeResource} 返回 null，compress 处 NPE——每次
 * 密钥协商都会在 logcat 刷一条 ShareObservers 异常（被捕获未致命，但污染日志且图标缺失）。
 *
 * <p><b>为什么放 app 源码里能生效</b>：injectIccoaDex 把 SDK dex 追加为 classesN.dex
 * （N≥2），排在 app 自己的 classes.dex / classes2.dex 之后；PathClassLoader 按
 * dexElements 顺序解析，同名类永远先命中本文件的版本（实际落在哪个 dex 由 D8 按
 * 引用数上限拆分决定，本工程实测在 classes2.dex——都先于注入 dex，遮蔽成立）。
 * SDK 其余字节码不动。
 *
 * <p><b>行为</b>：资源 id 解析不到时回退 app assets 的 {@code ic_ucar_default.png}；
 * 两条路都失败则返回 null（与修复前运行时实际表现一致——原来 setProductIcon 因 NPE
 * 根本没执行到，下游本就容忍 null）。R8 不认识注入 dex 的运行期引用，见
 * proguard-project.txt 的 -keep 规则。
 */
public class BitmapUtil {
    /** 回退图标：宿主 app assets 中的文件名（app/src/main/assets/）。 */
    private static final String FALLBACK_ASSET = "ic_ucar_default.png";

    public static byte[] decodeResource(Context context, int id) {
        Bitmap bitmap = null;
        try {
            bitmap = BitmapFactory.decodeResource(context.getResources(), id);
        } catch (Throwable ignored) {
            bitmap = null;
        }
        if (bitmap == null) {
            InputStream in = null;
            try {
                in = context.getAssets().open(FALLBACK_ASSET);
                bitmap = BitmapFactory.decodeStream(in);
            } catch (Throwable ignored) {
                bitmap = null;
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        if (bitmap == null) {
            return null;
        }
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream);
        bitmap.recycle();
        return outputStream.toByteArray();
    }
}
