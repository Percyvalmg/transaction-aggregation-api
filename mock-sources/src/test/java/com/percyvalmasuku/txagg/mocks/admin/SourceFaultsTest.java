package com.percyvalmasuku.txagg.mocks.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

/** The failure decision, with the random draw under the test's control. */
class SourceFaultsTest {

    @Test
    void aFractionalErrorRateFailsADrawBelowItAndServesADrawAtOrAboveIt() throws Exception {
        // errorRate 0.25 is 250000 millionths: draws 0 and 249999 fail, 250000 and 999999 do not.
        ScriptedDraws draws = new ScriptedDraws(0, 249_999, 250_000, 999_999);
        SourceFaults faults = new SourceFaults(draws);
        faults.replace(Source.EFT, new SourceFaults.Settings(0, false, new BigDecimal("0.25"), 0));

        List<Boolean> failed = List.of(
                faults.apply(Source.EFT), faults.apply(Source.EFT), faults.apply(Source.EFT), faults.apply(Source.EFT));

        assertThat(failed).containsExactly(true, true, false, false);
        assertThat(draws.bounds).containsOnly(1_000_000);
        assertThat(draws.remaining()).isZero();
    }

    @Test
    void failNextIsCountedBeforeAnyDrawAndRatesOfZeroOrOneDrawNothing() throws Exception {
        ScriptedDraws draws = new ScriptedDraws();
        SourceFaults faults = new SourceFaults(draws);
        faults.replace(Source.POS, new SourceFaults.Settings(0, false, BigDecimal.ZERO, 1));
        faults.replace(Source.CARD, new SourceFaults.Settings(0, false, BigDecimal.ONE, 0));

        assertThat(faults.apply(Source.POS)).isTrue();
        assertThat(faults.get(Source.POS).failNext()).isZero();
        assertThat(faults.apply(Source.POS)).isFalse();
        assertThat(faults.apply(Source.CARD)).isTrue();
        assertThat(faults.apply(Source.EFT)).isFalse();
        assertThat(draws.bounds).isEmpty();
    }

    /** Returns the scripted draws in order and records each bound asked for. */
    private static final class ScriptedDraws implements RandomGenerator {

        private final Deque<Integer> draws = new ArrayDeque<>();
        final List<Integer> bounds = new java.util.ArrayList<>();

        ScriptedDraws(Integer... draws) {
            this.draws.addAll(List.of(draws));
        }

        int remaining() {
            return draws.size();
        }

        @Override
        public int nextInt(int bound) {
            bounds.add(bound);
            return draws.removeFirst();
        }

        @Override
        public long nextLong() {
            throw new UnsupportedOperationException("only nextInt(bound) is drawn");
        }
    }
}
