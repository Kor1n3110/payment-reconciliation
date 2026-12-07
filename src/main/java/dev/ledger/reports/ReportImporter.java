package dev.ledger.reports;

import dev.ledger.importing.PaymentCsvReader;
import dev.ledger.importing.PaymentCsvReader.Row;
import dev.ledger.importing.RegistryError;
import dev.ledger.reconciliation.ReconciliationService;
import dev.ledger.reconciliation.ReconciliationService.Item;
import dev.ledger.reconciliation.ReconciliationService.Result;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class ReportImporter {
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final PaymentCsvReader reader = new PaymentCsvReader();
    private final ReconciliationService rules = new ReconciliationService();

    public ReportImporter(JdbcTemplate db, TransactionTemplate transaction) {
        this.db = db;
        this.transaction = transaction;
    }

    private record Registry(String name, String hash, List<Row> rows) {}
    private Registry parse(MultipartFile file, String source) throws IOException {
        if (file.getSize() > PaymentCsvReader.MAX_BYTES)
            throw new RegistryError("file_too_large",source,1,null,"Файл превышает 5 МиБ");
        byte[] bytes = file.getBytes();
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return new Registry(file.getOriginalFilename(),hash,reader.read(bytes,source));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private List<UUID> existing(Registry store, Registry provider) {
        return db.queryForList("select id from reports where store_hash=? and provider_hash=? and rules_version=?",
                UUID.class,store.hash,provider.hash,ReconciliationService.RULES_VERSION);
    }

    public UUID upload(MultipartFile storeFile, MultipartFile providerFile) throws IOException {
        Registry store = parse(storeFile,"store");
        Registry provider = parse(providerFile,"provider");
        var prior = existing(store,provider);
        if (!prior.isEmpty()) return prior.getFirst();
        var result = rules.reconcile(store.rows.stream().map(Row::payment).toList(),
                provider.rows.stream().map(Row::payment).toList());
        UUID id = UUID.randomUUID();
        try {
            transaction.executeWithoutResult(tx -> save(id,store,provider,result));
            return id;
        } catch (DuplicateKeyException conflict) {
            // PostgreSQL settled the competing insert; our transaction has rolled back.
            var winner = existing(store,provider);
            if (winner.isEmpty()) throw conflict;
            return winner.getFirst();
        }
    }

    private record Numbered(int number, Item item) {}
    private void save(UUID id, Registry store, Registry provider, Result r) {
        db.update("""
                insert into reports(id,store_filename,provider_filename,store_hash,provider_hash,rules_version,
                                    store_total,provider_total,item_count,problem_count) values (?,?,?,?,?,?,?,?,?,?)
                """,id,store.name,provider.name,store.hash,provider.hash,ReconciliationService.RULES_VERSION,
                r.store(),r.provider(),r.items().size(),r.problems());
        Map<String,Integer> numbers = new HashMap<>();
        var items = new ArrayList<Numbered>();
        for (Item item : r.items()) {
            int number = items.size()+1;
            numbers.put(item.paymentId(),number);
            items.add(new Numbered(number,item));
        }
        db.batchUpdate("""
                insert into reconciliation_items(report_id,item_no,payment_id,status,store_total,provider_total)
                values (?,?,?,?,?,?)
                """,items,500,(ps,n) -> {
                    ps.setObject(1,id);
                    ps.setInt(2,n.number);
                    ps.setString(3,n.item.paymentId());
                    ps.setString(4,n.item.status().name());
                    ps.setBigDecimal(5,n.item.store());
                    ps.setBigDecimal(6,n.item.provider());
                });
        saveRows(id,"store",store.rows,numbers);
        saveRows(id,"provider",provider.rows,numbers);
    }

    private void saveRows(UUID id,String source,List<Row> rows,Map<String,Integer> numbers) {
        db.batchUpdate("""
                insert into source_rows(report_id,item_no,source,record_no,raw_payment_id,raw_order_id,raw_amount,
                                        raw_currency,payment_id,order_id,amount,currency) values (?,?,?,?,?,?,?,?,?,?,?,'RUB')
                """,rows,500,(ps,row) -> {
                    ps.setObject(1,id);
                    ps.setInt(2,numbers.get(row.payment().paymentId()));
                    ps.setString(3,source);
                    ps.setInt(4,row.record());
                    for (int i=0; i<4; i++) ps.setString(5+i,row.raw().get(i));
                    ps.setString(9,row.payment().paymentId());
                    ps.setString(10,row.payment().orderId());
                    ps.setBigDecimal(11,row.payment().amount());
                });
    }
}
