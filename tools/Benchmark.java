import dev.ledger.reconciliation.Payment;
import dev.ledger.reconciliation.ReconciliationService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

class Benchmark {
    public static void main(String[] args) {
        var store = new ArrayList<Payment>(20_000);
        var provider = new ArrayList<Payment>(20_000);
        for (int i = 0; i < 20_000; i++) {
            var id = "P-" + i;
            var order = "A-" + (i/2);
            var amount = BigDecimal.valueOf(100_00L + i, 2);
            store.add(new Payment(id,order,amount));
            provider.add(new Payment(id,order,i%10==0 ? amount.add(new BigDecimal("0.01")) : amount));
        }
        var rules = new ReconciliationService();
        long[] times = new long[31];
        for (int i = -10; i < times.length; i++) {
            long start = System.nanoTime();
            var result = rules.reconcile(store,provider);
            long elapsed = System.nanoTime()-start;
            if (result.items().size()!=20_000 || result.problems()!=2_000
                    || result.difference().compareTo(new BigDecimal("-20.00"))!=0)
                throw new AssertionError("Unexpected reconciliation result");
            if (i>=0) times[i] = elapsed;
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,"median %.3f ms, p95 %.3f ms (31 runs)%n",
                times[15]/1e6,times[29]/1e6);
    }
}
