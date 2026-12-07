package dev.ledger.reconciliation;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static dev.ledger.reconciliation.ReconciliationService.Status.*;
import static org.assertj.core.api.Assertions.assertThat;

class ReconciliationServiceTest {
    final ReconciliationService service = new ReconciliationService();
    Payment p(String id, String order, String amount) { return new Payment(id, order, new BigDecimal(amount)); }

    @Test void oppositeDifferencesSurviveEqualTotals() {
        var r = service.reconcile(List.of(p("P-101","A-101","1000.00"), p("P-102","A-102","1490.00")),
                List.of(p("P-101","A-101","1081.00"), p("P-102","A-102","1409.00")));
        assertThat(r.store()).isEqualTo(new BigDecimal("2490.00"));
        assertThat(r.provider()).isEqualTo(r.store());
        assertThat(r.difference()).isEqualTo(new BigDecimal("0.00"));
        assertThat(r.problems()).isEqualTo(2);
        assertThat(r.items()).extracting("difference").containsExactly(new BigDecimal("-81.00"),new BigDecimal("81.00"));
    }

    @Test void independentPaymentsAndNumericEquality() {
        var a = List.of(p("P","A","10.0"),p("p","A","10.00"));
        assertThat(service.reconcile(a, a.reversed()).items()).extracting("status").containsExactly(MATCHED,MATCHED);
        assertThat(service.reconcile(List.of(a.getFirst()),List.of(p("P","A","10.00"))).problems()).isZero();
    }

    @Test void manualReviewHasPriorityAndEveryPhysicalRowCounts() {
        var a = p("p","a","50");
        var r = service.reconcile(List.of(a,a,p("q","x","10"),p("s","x","30")),
                List.of(p("p","b","100"),p("q","y","10.50"),p("t","y","20")));
        assertThat(r.items()).extracting("status").containsExactly(DUPLICATE, ORDER_CONFLICT, STORE_ONLY, PROVIDER_ONLY);
        assertThat(r.items().getFirst().difference()).isZero();
        assertThat(r.difference()).isEqualByComparingTo("9.50");
        assertThat(r.items().stream().map(ReconciliationService.Item::difference).reduce(BigDecimal.ZERO,BigDecimal::add))
                .isEqualByComparingTo(r.difference());
    }
}
