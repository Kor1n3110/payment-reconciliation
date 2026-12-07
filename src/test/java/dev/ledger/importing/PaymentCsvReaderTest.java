package dev.ledger.importing;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class PaymentCsvReaderTest {
    final PaymentCsvReader reader = new PaymentCsvReader();
    final String header = "payment_id;order_id;amount;currency\r\n";
    java.util.List<PaymentCsvReader.Row> read(String csv) {
        return reader.read(csv.getBytes(StandardCharsets.UTF_8),"provider");
    }

    @Test void logicalRecordsPreserveOriginalFields() {
        var rows = read("\ufeff"+header+"\" P;1 \";\"A\"\"1\nЗаказ\";00010,0;RUB\r\np;b;0.01;RUB");
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().raw()).containsExactly(" P;1 ","A\"1\nЗаказ","00010,0","RUB");
        assertThat(rows.getFirst().payment().paymentId()).isEqualTo("P;1");
        assertThat(rows.getFirst().payment().amount().toPlainString()).isEqualTo("10.00");
        assertThat(rows.getLast().record()).isEqualTo(3);
        assertThat(read(header)).isEmpty();
    }

    @ParameterizedTest @ValueSource(strings={"-1","0","0,000","1.999","1e2","1 000","99999999999999999",""})
    void invalidAmountsIdentifyTheSource(String amount) {
        assertThatThrownBy(() -> read(header+"p;o;5;RUB\nq;o;"+amount+";RUB"))
                .isInstanceOfSatisfying(RegistryError.class,e -> {
                    assertThat(e.source).isEqualTo("provider");
                    assertThat(e.field).isEqualTo("amount");
                    assertThat(e.record).isEqualTo(3);
                });
    }

    @ParameterizedTest @ValueSource(strings={"p;o;1;USD",";o;1;RUB","p;;1;RUB","p;o;1","p;o;1;RUB;",
            "\"open;o;1;RUB","p;bad\"quote;1;RUB","\"p\"x;o;1;RUB"})
    void rejectsMalformedRows(String row) {
        assertThatThrownBy(() -> read(header+row)).isInstanceOf(RegistryError.class);
    }

    @Test void validatesHeadersEncodingAndLimits() {
        assertThatThrownBy(() -> read("id;order_id;amount;currency")).isInstanceOf(RegistryError.class);
        byte[] prefix = (header+"p;").getBytes(StandardCharsets.UTF_8);
        byte[] invalid = Arrays.copyOf(prefix,prefix.length+1);
        invalid[prefix.length] = (byte)0xff;
        assertThatThrownBy(() -> reader.read(invalid,"store")).isInstanceOfSatisfying(RegistryError.class,
                e -> assertThat(e.code).isEqualTo("invalid_utf8"));
        assertThatThrownBy(() -> read(header+"p;o;1;RUB\n".repeat(20001))).isInstanceOfSatisfying(RegistryError.class,
                e -> assertThat(e.record).isEqualTo(20002));
        assertThatThrownBy(() -> reader.read(new byte[5*1024*1024+1],"store")).isInstanceOf(RegistryError.class);
        assertThatThrownBy(() -> read(header+"p;o;9999999999999999.99;RUB\nq;o;0.01;RUB"))
                .isInstanceOfSatisfying(RegistryError.class,e -> assertThat(e.code).isEqualTo("total_overflow"));
    }
}
