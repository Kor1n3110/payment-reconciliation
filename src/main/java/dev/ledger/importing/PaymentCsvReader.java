package dev.ledger.importing;

import dev.ledger.reconciliation.Payment;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class PaymentCsvReader {
    public static final int MAX_BYTES = 5 * 1024 * 1024;
    public static final int MAX_ROWS = 20_000;
    private static final List<String> HEADER = List.of("payment_id","order_id","amount","currency");
    private static final Pattern DECIMAL = Pattern.compile("[0-9]++(?:[.,][0-9]{1,2})?");
    private static final BigDecimal MAX = new BigDecimal("9999999999999999.99");

    public record Row(int record, List<String> raw, Payment payment) {}

    public List<Row> read(byte[] bytes, String source) {
        if (bytes.length > MAX_BYTES)
            throw new RegistryError("file_too_large",source,1,null,"Файл превышает 5 МиБ");
        var csv = new Cursor(bytes, source);
        List<String> header = csv.next();
        for (int i = 0; i < HEADER.size(); i++) {
            if (header == null || i >= header.size() || !header.get(i).equals(HEADER.get(i)))
                throw csv.error("invalid_header",HEADER.get(i),"Ожидается заголовок " + HEADER.get(i));
        }

        var rows = new ArrayList<Row>();
        var total = BigDecimal.ZERO;
        while (csv.more()) {
            csv.record++;
            if (rows.size() == MAX_ROWS) throw csv.error("too_many_rows",null,"Допустимо до 20 000 записей");
            List<String> fields = csv.next();
            if (fields.size() != 4) throw csv.error("column_count",null,"Ожидается четыре колонки");
            String id = identifier(csv,fields.get(0),"payment_id");
            String order = identifier(csv,fields.get(1),"order_id");
            BigDecimal amount = amount(csv,fields.get(2));
            if (!"RUB".equals(fields.get(3))) throw csv.error("invalid_currency","currency","Допустима только RUB");
            total = total.add(amount);
            if (total.compareTo(MAX) > 0) throw csv.error("total_overflow","amount","Итог файла превышает NUMERIC(18,2)");
            rows.add(new Row(csv.record,List.copyOf(fields),new Payment(id,order,amount)));
        }
        return List.copyOf(rows);
    }

    private String identifier(Cursor csv, String input, String field) {
        String value = input.strip();
        if (value.isEmpty()) throw csv.error("missing_id",field,"Идентификатор обязателен");
        return value;
    }

    private BigDecimal amount(Cursor csv, String value) {
        if (!DECIMAL.matcher(value).matches()) {
            if (value.matches("[0-9]++[.,][0-9]{3,}+"))
                throw csv.error("invalid_amount","amount","Допустимо не более двух знаков после запятой");
            throw csv.error("invalid_amount","amount","Нужно положительное число с точностью до двух знаков после запятой");
        }
        int start = 0;
        while (start + 1 < value.length() && value.charAt(start) == '0'
                && Character.isDigit(value.charAt(start + 1))) start++;
        String significant = value.substring(start);
        if (significant.length() > 19) throw csv.error("invalid_amount","amount","Сумма превышает NUMERIC(18,2)");
        var decimal = new BigDecimal(significant.replace(',','.')).setScale(2);
        if (decimal.signum() <= 0 || decimal.compareTo(MAX) > 0)
            throw csv.error("invalid_amount","amount","Сумма должна быть положительной в пределах NUMERIC(18,2)");
        return decimal;
    }

    // Delimiters and quotes are single ASCII bytes in UTF-8. Decode each completed
    // field strictly so malformed UTF-8 gets the logical record and column number.
    private static final class Cursor {
        final byte[] bytes;
        final String source;
        final java.nio.charset.CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();
        int offset;
        int record = 1;

        Cursor(byte[] bytes, String source) {
            this.bytes = bytes;
            this.source = source;
            if (bytes.length >= 3 && bytes[0] == (byte)0xef && bytes[1] == (byte)0xbb && bytes[2] == (byte)0xbf)
                offset = 3;
        }
        boolean more() { return offset < bytes.length; }
        RegistryError error(String code,String field,String message) {
            return new RegistryError(code,source,record,field,message);
        }

        List<String> next() {
            if (!more()) return null;
            var fields = new ArrayList<String>(4);
            while (true) {
                if (fields.size() == 4) throw error("column_count",null,"Ожидается четыре колонки");
                boolean quoted = more() && bytes[offset] == '"';
                if (quoted) offset++;
                int start = offset;
                while (more()) {
                    int c = bytes[offset];
                    if (c == '"') {
                        if (!quoted) throw error("csv_syntax",null,"Кавычка внутри неэкранированного поля");
                        if (offset+1 == bytes.length || bytes[offset+1] != '"') break;
                        offset += 2;
                    } else {
                        if (!quoted && (c == ';' || c == '\r' || c == '\n')) break;
                        offset++;
                    }
                }
                String field = HEADER.get(fields.size());
                String value;
                try {
                    value = decoder.decode(ByteBuffer.wrap(bytes,start,offset-start)).toString();
                } catch (CharacterCodingException e) {
                    throw error("invalid_utf8",field,"Ожидается кодировка UTF-8");
                }
                if (value.indexOf('\0') >= 0) throw error("invalid_character",field,"Недопустимый нулевой символ");
                if (quoted) {
                    if (!more()) throw error("csv_syntax",null,"Нет закрывающей кавычки");
                    offset++;
                    value = value.replace("\"\"","\"");
                }
                fields.add(value);
                if (!more()) return fields;
                int delimiter = bytes[offset++];
                if (delimiter == ';') continue;
                if (delimiter == '\r' && more() && bytes[offset] == '\n') offset++;
                if (delimiter == '\r' || delimiter == '\n') return fields;
                throw error("csv_syntax",null,"Ожидается разделитель после закрывающей кавычки");
            }
        }
    }
}
