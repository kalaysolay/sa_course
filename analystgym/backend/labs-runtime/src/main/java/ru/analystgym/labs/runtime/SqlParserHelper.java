package ru.analystgym.labs.runtime;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;

/** Одноразовый процесс проверки SQL. В stdin только документ и пределы, в stdout только один байт. */
public final class SqlParserHelper {
    static final int PROTOCOL = 1;
    static final int MAX_QUERY_BYTES = 16 * 1024;
    static final int MAX_RELATIONS = 128;
    static final int MAX_DEPTH = 64;
    static final int MAX_TOKENS = 8192;
    private static final int MAX_INPUT = MAX_QUERY_BYTES + 65 * MAX_RELATIONS + 32;

    private SqlParserHelper() { }

    /** Возвращает 1 только после полного разбора и проверки. Тексты SQL и ошибок не выводятся. */
    public static void main(String[] args) {
        boolean permitted = false;
        try {
            byte[] input = System.in.readNBytes(MAX_INPUT + 1);
            if (args.length == 0 && input.length <= MAX_INPUT) permitted = permits(input);
        } catch (IOException | RuntimeException ignored) {
            // Частичный или неподдерживаемый запрос всегда остаётся закрыт.
        }
        System.out.write(permitted ? 1 : 0);
        System.out.flush();
    }

    private static boolean permits(byte[] input) throws IOException {
        try (var data = new DataInputStream(new ByteArrayInputStream(input))) {
            if (data.readInt() != PROTOCOL) return false;
            int tokens = data.readInt();
            int depth = data.readInt();
            int count = data.readUnsignedShort();
            if (tokens < 1 || tokens > MAX_TOKENS || depth < 1 || depth > MAX_DEPTH || count > MAX_RELATIONS) return false;
            var relations = new HashSet<String>();
            for (int i = 0; i < count; i++) {
                if (!relations.add(SqlParserTokens.name(data.readUTF()))) return false;
            }
            int length = data.readInt();
            if (length < 1 || length > MAX_QUERY_BYTES || length != data.available()) return false;
            var decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data.readNBytes(length)));
            return SqlParserPolicy.permits(decoded.toString(), relations, tokens, depth);
        }
    }
}
