package com.omnipay.payments;

import static com.omnipay.payments.PaymentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PaymentStateMachineTest {

    @Test
    void theNormalPathIsAllowed() {
        PaymentStatus[] path = {CREATED, PROCESSING, AUTHORIZED, CAPTURED, SETTLED};
        for (int i = 1; i < path.length; i++) {
            assertThat(PaymentStateMachine.canMove(path[i - 1], path[i])).isTrue();
        }
    }

    @Test
    void moneyCannotBeCapturedWithoutAuthorisationAndFailureIsFinal() {
        assertThat(PaymentStateMachine.canMove(CREATED, CAPTURED)).isFalse();
        assertThat(PaymentStateMachine.canMove(PROCESSING, CAPTURED)).isFalse();
        assertThat(PaymentStateMachine.canMove(FAILED, AUTHORIZED)).isFalse();
        assertThat(PaymentStateMachine.canMove(CAPTURED, FAILED)).isFalse();
        assertThat(PaymentStateMachine.isFinal(FAILED)).isTrue();
        assertThat(PaymentStateMachine.isFinal(REFUNDED)).isTrue();
        assertThat(PaymentStateMachine.isFinal(UNKNOWN)).isFalse();
    }

    @Test
    void nothingMovesToItselfOrBackToTheStart() {
        for (PaymentStatus from : PaymentStatus.values()) {
            assertThat(PaymentStateMachine.canMove(from, from)).as(from.name()).isFalse();
            assertThat(PaymentStateMachine.canMove(from, CREATED)).as(from.name()).isFalse();
        }
    }
}
