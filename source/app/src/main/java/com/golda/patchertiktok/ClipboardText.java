package com.golda.patchertiktok;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;

/** Clipboard access can be denied, and large reports can exceed the binder limit. */
final class ClipboardText {
    private ClipboardText() { }

    static boolean copy(Context context, String label, String text) {
        try {
            ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
            if (clipboard == null) return false;
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static CharSequence read(Context context) {
        try {
            ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
            ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
            return clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getText();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
