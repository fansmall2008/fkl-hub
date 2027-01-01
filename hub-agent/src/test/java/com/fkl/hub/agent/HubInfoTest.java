package com.fkl.hub.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class HubInfoTest {

    @Test
    void exposesProductIdentity() {
        assertEquals("fkl-hub", HubInfo.NAME);
        assertFalse(HubInfo.VERSION.isBlank());
    }
}
