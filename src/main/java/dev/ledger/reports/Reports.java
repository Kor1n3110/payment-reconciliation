package dev.ledger.reports;

import dev.ledger.reconciliation.ReconciliationService.Status;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

@Repository
public class Reports {
    public record Summary(UUID id,String storeFilename,String providerFilename,String storeHash,String providerHash,
            String rulesVersion,OffsetDateTime createdAt,BigDecimal storeTotal,BigDecimal providerTotal,
            BigDecimal difference,int itemCount,int problems) {}
    public record Line(int number,String paymentId,String orderId,Status status,BigDecimal store,BigDecimal provider,BigDecimal difference) {}
    public record Fields(String paymentId,String orderId,String amount,String currency) {}
    public record SourceRow(String source,int record,Fields raw,Fields normalized) {}
    public record Detail(Line item,List<SourceRow> rows) {}
    public record Page(Summary summary,List<Line> items,int filteredCount,int page,int size,int pages) {}

    private final JdbcTemplate db;
    public Reports(JdbcTemplate db) { this.db = db; }

    private static <T> T require(List<T> rows) {
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Отчёт или платёж не найден");
        return rows.getFirst();
    }

    private Summary summary(UUID id) {
        return require(db.query("select * from reports where id=?", (rs,n) -> {
            BigDecimal store = rs.getBigDecimal("store_total");
            BigDecimal provider = rs.getBigDecimal("provider_total");
            return new Summary(id,rs.getString("store_filename"),rs.getString("provider_filename"),
                    rs.getString("store_hash"),rs.getString("provider_hash"),rs.getString("rules_version"),
                    rs.getObject("created_at",OffsetDateTime.class),store,provider,store.subtract(provider),
                    rs.getInt("item_count"),rs.getInt("problem_count"));
        },id));
    }

    private static final String LINE_FIELDS = """
            select i.*, (select s.order_id from source_rows s where s.report_id=i.report_id and s.item_no=i.item_no
                         order by s.source desc,s.record_no limit 1) as first_order
            """;

    private Line line(ResultSet rs,int n) throws SQLException {
        return new Line(rs.getInt("item_no"),rs.getString("payment_id"),rs.getString("first_order"),Status.valueOf(rs.getString("status")),
                rs.getBigDecimal("store_total"),rs.getBigDecimal("provider_total"),rs.getBigDecimal("difference"));
    }

    public Page page(UUID id,String status,String query,int page,int size) {
        if (page < 1 || size < 1 || size > 100 || query.indexOf(0) >= 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Проверьте параметры поиска и страницы");
        String where = " from reconciliation_items i where i.report_id=?";
        List<Object> args = new ArrayList<>();
        args.add(id);
        if (!status.isEmpty()) {
            try { Status.valueOf(status); } catch (IllegalArgumentException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Неизвестный статус");
            }
            where += " and i.status=?";
            args.add(status);
        }
        if (!query.isEmpty()) {
            where += """
                     and (strpos(i.payment_id,?)>0 or exists (select 1 from source_rows s
                          where s.report_id=i.report_id and s.item_no=i.item_no and strpos(s.order_id,?)>0))
                    """;
            args.add(query);
            args.add(query);
        }
        Summary summary = summary(id);
        int count = db.queryForObject("select count(*)"+where,Integer.class,args.toArray());
        int pages = Math.max(1,(count+size-1)/size);
        if (page > pages) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Страница вне диапазона");
        args.add(size);
        args.add((page-1)*size);
        return new Page(summary,db.query(LINE_FIELDS+where+" order by i.item_no limit ? offset ?",this::line,args.toArray()),
                count,page,size,pages);
    }

    public Detail detail(UUID id,int number) {
        Line item = require(db.query(LINE_FIELDS+" from reconciliation_items i where i.report_id=? and i.item_no=?",
                this::line,id,number));
        var rows = db.query("""
                select * from source_rows where report_id=? and item_no=?
                order by case source when 'store' then 0 else 1 end, record_no
                """,(rs,n) -> new SourceRow(rs.getString("source"),rs.getInt("record_no"),
                        new Fields(rs.getString("raw_payment_id"),rs.getString("raw_order_id"),
                                rs.getString("raw_amount"),rs.getString("raw_currency")),
                        new Fields(rs.getString("payment_id"),rs.getString("order_id"),
                                rs.getBigDecimal("amount").toPlainString(),rs.getString("currency"))),id,number);
        return new Detail(item,rows);
    }
}
