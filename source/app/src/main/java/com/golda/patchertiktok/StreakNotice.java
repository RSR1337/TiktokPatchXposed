package com.golda.patchertiktok;

import android.content.Context;

import com.golda.patchertiktok.I18n.S;

/** Tells the user when TikTok did not accept an automatic streak. Posted as TikTok's own notification. */
final class StreakNotice {
    private static final String CHANNEL = "tiktokpatchxposed_streaks";
    private static final int ID = 0x7470_0001;

    private StreakNotice() { }

    static void failed(Context context) {
        Notices.post(context, CHANNEL, I18n.get(S.STREAK_CHANNEL), ID, android.R.drawable.stat_sys_warning,
                I18n.get(S.STREAK_FAILED_TITLE), I18n.get(S.STREAK_FAILED_TEXT), Notices.launch(context));
    }
}
