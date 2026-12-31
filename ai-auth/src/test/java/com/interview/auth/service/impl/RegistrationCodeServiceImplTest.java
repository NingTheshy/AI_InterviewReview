package com.interview.auth.service.impl;

import com.interview.auth.config.RegistrationCodeProperties;
import com.interview.auth.service.RegistrationCodeSender;
import com.interview.auth.support.RegistrationCodeStore;
import com.interview.auth.support.RegistrationRequestSource;
import com.interview.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RegistrationCodeServiceImplTest {
    final RegistrationCodeStore store = mock(RegistrationCodeStore.class);
    final RegistrationCodeSender sender = mock(RegistrationCodeSender.class);
    final RegistrationRequestSource source = mock(RegistrationRequestSource.class);
    final RegistrationCodeServiceImpl service = new RegistrationCodeServiceImpl(store, sender, new RegistrationCodeProperties(), source);

    @Test
    void activationTimeoutReadbackCanConfirmAcceptedSendWithoutResending() {
        when(store.activate(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("lost response"));
        when(store.wasActivated(anyString())).thenReturn(true);
        assertDoesNotThrow(() -> service.send("  Person@Example.com  "));
        verify(sender).send(eq("person@example.com"), matches("[0-9]{6}"), eq(300));
    }

    @Test
    void uncertainActivationNeverBlindlyRestoresOldCodeOrResends() {
        when(store.activate(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("lost response"));
        when(store.wasActivated(anyString())).thenThrow(new IllegalStateException("redis down"));
        assertEquals(1010, assertThrows(BusinessException.class, () -> service.send("person@example.com")).getCode());
        verify(sender, times(1)).send(anyString(), anyString(), anyInt());
        verify(store, never()).finish(anyString(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void failedReservationNeverCallsEmailProvider() {
        when(store.reserveSend(anyString(), any(), anyString())).thenThrow(new IllegalStateException("redis down"));
        assertEquals(1012, assertThrows(BusinessException.class, () -> service.send("person@example.com")).getCode());
        verifyNoInteractions(sender);
    }
}
