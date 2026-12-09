package com.golda.patchertiktok;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

public class InboxReadAllTest {
    enum Scope { ALL, NONE_MESSAGE_REQUEST }
    enum Risk { ALL_STRANGER, ALL_RISKY }

    static final class LegacyStore {
        public List<String> getAll(int limit, int offset, Scope scope, Object filter, boolean sort) {
            return Collections.emptyList();
        }
    }

    static final class Modern48Store {
        public Object unrelated(int a, Risk risk, Object b, boolean c) {
            return null;
        }

        public Object getAll(int limit, Scope scope, Object filter, boolean sort) {
            return Collections.emptyList();
        }
    }

    @Test
    public void findsLegacyAndModernGetAllSignaturesByAllEnum() {
        Method legacy = InboxReadAll.findAllChatsMethod(LegacyStore.class);
        assertNotNull(legacy);
        assertEquals(5, legacy.getParameterCount());

        Method modern = InboxReadAll.findAllChatsMethod(Modern48Store.class);
        assertNotNull(modern);
        assertEquals("getAll", modern.getName());
        assertEquals(4, modern.getParameterCount());
    }
}
