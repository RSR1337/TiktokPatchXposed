package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.Locale;
import java.util.Map;

import org.junit.Test;

public class I18nTest {
    @Test
    public void everyTableHasEveryString() {
        for (Map.Entry<String, String[]> table : I18n.tables().entrySet()) {
            assertEquals(table.getKey(), I18n.S.values().length, table.getValue().length);
            for (String value : table.getValue()) assertFalse(table.getKey(), value.trim().isEmpty());
        }
    }

    @Test
    public void settingsErrorsAreDistinctFromDownloadsInEveryLanguage() {
        for (Map.Entry<String, String[]> table : I18n.tables().entrySet()) {
            java.util.Set<String> messages = new java.util.HashSet<>();
            for (I18n.S key : new I18n.S[]{I18n.S.DL_FAILED, I18n.S.REPORT_COPY_FAILED, I18n.S.REPORT_SAVE_FAILED,
                    I18n.S.BACKUP_COPY_FAILED, I18n.S.BACKUP_SAVE_FAILED, I18n.S.BACKUP_INVALID,
                    I18n.S.BACKUP_READ_FAILED, I18n.S.BACKUP_TOO_LARGE, I18n.S.BACKUP_APPLY_FAILED,
                    I18n.S.FILE_PICKER_FAILED, I18n.S.FONT_FAILED, I18n.S.FONT_READ_FAILED,
                    I18n.S.FONT_TOO_LARGE, I18n.S.FONT_SAVE_FAILED, I18n.S.RESET_FAILED}) {
                org.junit.Assert.assertTrue(table.getKey() + " " + key, messages.add(table.getValue()[key.ordinal()]));
            }
        }
    }

    @Test
    public void arabicHasItsOwnTable() {
        I18n.use(Locale.forLanguageTag("ar"));
        assertEquals("حظر الإعلانات", I18n.get(I18n.S.ADS));
        assertEquals("تعذّر نسخ التقرير. جرّب حفظه في ملف.", I18n.get(I18n.S.REPORT_COPY_FAILED));
        assertEquals("تعذّر حفظ التقرير. جرّب مجلدًا آخر.", I18n.get(I18n.S.REPORT_SAVE_FAILED));
        assertEquals("تعذّر حفظ النسخة الاحتياطية. جرّب مجلدًا آخر.", I18n.get(I18n.S.BACKUP_SAVE_FAILED));
        I18n.use(Locale.ENGLISH);
    }

    @Test
    public void unknownLanguageFallsBackToEnglish() {
        I18n.use(Locale.JAPANESE);
        assertEquals("Block ads", I18n.get(I18n.S.ADS));
        I18n.use(Locale.forLanguageTag("kk"));
        assertEquals("Блокировать рекламу", I18n.get(I18n.S.ADS));
        I18n.use(Locale.forLanguageTag("in"));
        assertEquals("Blokir iklan", I18n.get(I18n.S.ADS));
        I18n.use(Locale.ENGLISH);
    }
}
