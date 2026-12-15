package com.xreal.aurahacks;

import android.app.LocaleManager;
import android.content.Context;
import android.os.LocaleList;

import java.util.Locale;

/**
 * Pure Android 14 (API 34) per-app language manager using native LocaleManager.
 * Zero AndroidX dependencies. Supports "system" (Follow system), "en", and "zh-CN".
 */
public final class LocaleHelper {
    public static final String LANG_SYSTEM = "system";
    public static final String LANG_EN = "en";
    public static final String LANG_ZH_CN = "zh-CN";

    private LocaleHelper() {}

    public static String getSavedLanguage(Context ctx) {
        try {
            LocaleManager lm = ctx.getSystemService(LocaleManager.class);
            if (lm != null) {
                LocaleList appLocales = lm.getApplicationLocales();
                if (appLocales != null) {
                    if (appLocales.isEmpty()) {
                        return LANG_SYSTEM;
                    }
                    Locale first = appLocales.get(0);
                    if (first != null) {
                        if ("zh".equalsIgnoreCase(first.getLanguage())) {
                            return LANG_ZH_CN;
                        }
                        if ("en".equalsIgnoreCase(first.getLanguage())) {
                            return LANG_EN;
                        }
                    }
                    return LANG_SYSTEM;
                }
            }
        } catch (Throwable ignored) {}
        String saved = Prefs.getString(ctx, Prefs.KEY_APP_LANGUAGE, LANG_SYSTEM);
        if (LANG_EN.equals(saved) || LANG_ZH_CN.equals(saved)) return saved;
        return LANG_SYSTEM;
    }

    public static int languageSegmentIndex(Context ctx) {
        String lang = getSavedLanguage(ctx);
        if (LANG_EN.equals(lang)) return 1;
        if (LANG_ZH_CN.equals(lang)) return 2;
        return 0;
    }

    public static String languageFromSegmentIndex(int idx) {
        if (idx == 1) return LANG_EN;
        if (idx == 2) return LANG_ZH_CN;
        return LANG_SYSTEM;
    }

    public static void applyLanguage(Context ctx, String langTag) {
        String norm = (LANG_EN.equals(langTag) || LANG_ZH_CN.equals(langTag)) ? langTag : LANG_SYSTEM;
        Prefs.putString(ctx, Prefs.KEY_APP_LANGUAGE, norm);
        try {
            LocaleManager lm = ctx.getSystemService(LocaleManager.class);
            if (lm != null) {
                LocaleList target = LANG_SYSTEM.equals(norm)
                        ? LocaleList.getEmptyLocaleList()
                        : LocaleList.forLanguageTags(norm);
                lm.setApplicationLocales(target);
            }
        } catch (Throwable ignored) {}
    }

    public static Locale getActiveLocale(Context ctx) {
        if (ctx != null) {
            try {
                LocaleList list = ctx.getResources().getConfiguration().getLocales();
                if (list != null && !list.isEmpty()) {
                    Locale l = list.get(0);
                    if (l != null) return l;
                }
            } catch (Throwable ignored) {}
        }
        return Locale.getDefault();
    }

    public static boolean isChinese(Context ctx) {
        return UiLabels.isChinese(getActiveLocale(ctx));
    }
}
