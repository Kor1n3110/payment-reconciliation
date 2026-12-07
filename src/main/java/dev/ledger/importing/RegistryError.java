package dev.ledger.importing;

public final class RegistryError extends RuntimeException {
    public final String code, source, field;
    public final int record;

    public RegistryError(String code, String source, int record, String field, String message) {
        super(message);
        this.code = code;
        this.source = source;
        this.record = record;
        this.field = field;
    }
}
