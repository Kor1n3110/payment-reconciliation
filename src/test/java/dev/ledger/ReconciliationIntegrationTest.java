package dev.ledger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ReconciliationIntegrationTest {
    @Container static final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",pg::getJdbcUrl);
        r.add("spring.datasource.username",pg::getUsername);
        r.add("spring.datasource.password",pg::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final String header = "payment_id;order_id;amount;currency\n";
    final String store = header+"P-101;A-101;1000,00;RUB\nP-102;A-102;1490,00;RUB\n";
    final String provider = header+"P-101;A-101;1081,00;RUB\nP-102;A-102;1409,00;RUB\n";

    @BeforeEach void clear() { db.execute("truncate reports cascade"); }

    MockMultipartFile file(String side,String name,String contents) {
        return new MockMultipartFile(side,name,"text/csv",contents.getBytes(StandardCharsets.UTF_8));
    }
    String upload(String name,String a,String b) throws Exception {
        var res = mvc.perform(multipart("/api/reports").file(file("store",name,a)).file(file("provider","p.csv",b)))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(res.getResponse().getContentAsByteArray()).get("id").asText();
    }
    JsonNode read(String url) throws Exception {
        var res = mvc.perform(get(url)).andExpect(status().isOk()).andReturn();
        return json.readTree(res.getResponse().getContentAsByteArray());
    }
    int count(String table) { return db.queryForObject("select count(*) from "+table,Integer.class); }

    @Test void persistedReportHasStableSummaryAndTraceableSources() throws Exception {
        String id = upload("s.csv",store,provider);
        String url = "/api/reports/"+id;
        JsonNode full = read(url);
        var summary = full.get("summary");
        assertThat(summary.get("storeTotal").isTextual()).isTrue();
        assertThat(summary.get("storeTotal").textValue()).isEqualTo("2490.00");
        assertThat(summary.get("providerTotal").textValue()).isEqualTo("2490.00");
        assertThat(summary.get("difference").textValue()).isEqualTo("0.00");
        assertThat(summary.get("problems").asInt()).isEqualTo(2);
        BigDecimal sum = BigDecimal.ZERO;
        for (var item : full.get("items")) sum = sum.add(new BigDecimal(item.get("difference").textValue()));
        assertThat(sum).isEqualByComparingTo(summary.get("difference").textValue());
        assertThat(read(url+"?status=MATCHED").get("summary")).isEqualTo(summary);
        var paged = read(url+"?page=2&size=1");
        assertThat(paged.get("summary")).isEqualTo(summary);
        assertThat(paged.at("/items/0/paymentId").textValue()).isEqualTo("P-102");
        assertThat(read(url+"?q=A-101").get("filteredCount").asInt()).isEqualTo(1);
        var detail = read(url+"/items/1");
        assertThat(detail.get("rows").size()).isEqualTo(2);
        assertThat(detail.at("/rows/1/raw/amount").textValue()).isEqualTo("1081,00");
        assertThat(detail.at("/rows/1/normalized/amount").textValue()).isEqualTo("1081.00");
        assertThat(detail.at("/rows/1/record").intValue()).isEqualTo(2);
        assertThat(read(url).at("/summary/storeHash").asText()).hasSize(64);
        assertThat(upload("renamed.csv",store,provider)).isEqualTo(id);
        assertThat(upload("s.csv",store.replace("1000,00","1000,01"),provider)).isNotEqualTo(id);
    }

    @Test void simultaneousFirstUploadPublishesExactlyOneCopy() throws Exception {
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<String> send = () -> {
                gate.await(10,TimeUnit.SECONDS);
                return upload("store.csv",store,provider);
            };
            var first = pool.submit(send);
            var second = pool.submit(send);
            assertThat(first.get(30,TimeUnit.SECONDS)).isEqualTo(second.get(30,TimeUnit.SECONDS));
        }
        assertThat(count("reports")).isOne();
        assertThat(count("source_rows")).isEqualTo(4);
        assertThat(count("reconciliation_items")).isEqualTo(2);
    }

    @Test void invalidLastRecordLeavesDatabaseEmpty() throws Exception {
        mvc.perform(multipart("/api/reports").file(file("store","s",store)).file(file("provider","p",provider+"x;a;0.009;RUB")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.source").value("provider"))
                .andExpect(jsonPath("$.record").value(4)).andExpect(jsonPath("$.field").value("amount"));
        assertThat(count("reports")).isZero();
        assertThat(count("source_rows")).isZero();
        assertThat(count("reconciliation_items")).isZero();
    }

    @Test void emptyOneSidedDuplicateAndOrderConflict() throws Exception {
        String empty = upload("s",header,header);
        assertThat(read("/api/reports/"+empty).at("/summary/itemCount").intValue()).isZero();
        String id = upload("s",header+"p;a;50;RUB\np;a;50;RUB\nq;b;10;RUB\ns;c;30;RUB",
                header+"p;a;100;RUB\nq;d;11;RUB\nt;e;20;RUB");
        String url = "/api/reports/"+id;
        assertThat(read(url+"/items/1").get("rows").size()).isEqualTo(3);
        assertThat(read(url+"/items/1").at("/item/status").asText()).isEqualTo("DUPLICATE");
        assertThat(read(url+"/items/1").at("/item/difference").asText()).isEqualTo("0.00");
        var conflict = read(url+"/items/2");
        assertThat(conflict.at("/item/status").asText()).isEqualTo("ORDER_CONFLICT");
        assertThat(conflict.at("/rows/0/raw/orderId").asText()).isEqualTo("b");
        assertThat(conflict.at("/rows/1/raw/orderId").asText()).isEqualTo("d");
        assertThat(read(url+"?status=STORE_ONLY").at("/items/0/difference").asText()).isEqualTo("30.00");
        assertThat(read(url+"?status=PROVIDER_ONLY").at("/items/0/difference").asText()).isEqualTo("-20.00");
        id = upload("s",header,provider);
        assertThat(read("/api/reports/"+id).at("/summary/difference").asText()).isEqualTo("-2490.00");
    }

    @Test void oneSidedPaymentsExplainTheNetDifference() throws Exception {
        String id = upload("s",header+"p;a;30;RUB",header+"q;a;20;RUB");
        JsonNode report = read("/api/reports/"+id);
        assertThat(report.at("/summary/problems").intValue()).isEqualTo(2);
        assertThat(report.at("/summary/difference").textValue()).isEqualTo("10.00");
    }

    @Test void pagesDistinguishEmptyMatchedAndFilteredReports() throws Exception {
        String empty = upload("s",header,header);
        String matched = upload("s",store,store);
        mvc.perform(get("/reports/"+empty)).andExpect(content().string(org.hamcrest.Matchers.containsString("В реестрах нет платежей")));
        mvc.perform(get("/reports/"+matched)).andExpect(content().string(org.hamcrest.Matchers.containsString("Все платежи совпали")));
        mvc.perform(get("/reports/"+matched+"?q=absent")).andExpect(content().string(org.hamcrest.Matchers.containsString("По запросу ничего не найдено")));
    }

    @Test void requestErrors() throws Exception {
        String url = "/api/reports/"+upload("s",header,header);
        mvc.perform(post("/api/reports")).andExpect(status().isBadRequest());
        mvc.perform(get(url+"?status=oops")).andExpect(status().isBadRequest());
        mvc.perform(get(url+"?page=zero")).andExpect(status().isBadRequest());
        mvc.perform(get(url+"/items/1")).andExpect(status().isNotFound());
        mvc.perform(get("/api/reports/"+UUID.randomUUID())).andExpect(status().isNotFound());
        mvc.perform(multipart("/api/reports").file(file("store","s",store))).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/reports").file(new MockMultipartFile("store","s","text/csv",new byte[5242881]))
                .file(file("provider","p",provider))).andExpect(status().isPayloadTooLarge());
    }
}
