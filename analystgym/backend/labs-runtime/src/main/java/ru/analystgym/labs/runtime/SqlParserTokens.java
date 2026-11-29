package ru.analystgym.labs.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Сверяет весь исходный текст с токенами, выведенными из поддерживаемых узлов дерева. */
final class SqlParserTokens {
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z_0-9]{0,62}");

    private SqlParserTokens() { }

    static List<String> read(String input, int maxTokens, int maxDepth) {
        var tokens = new ArrayList<String>();
        int depth = 0;
        for (int index = 0; index < input.length();) {
            char symbol = input.charAt(index);
            if (" \t\r\n\f".indexOf(symbol) >= 0) {
                index++;
                continue;
            }
            if (tokens.size() == maxTokens) throw rejected();
            int start = index++;
            if (letter(symbol)) {
                while (index < input.length() && (letter(input.charAt(index)) || digit(input.charAt(index)))) index++;
                tokens.add(name(input.substring(start, index)));
            } else if (digit(symbol) || (symbol == '.' && index < input.length() && digit(input.charAt(index)))) {
                while (index < input.length() && digit(input.charAt(index))) index++;
                if (symbol != '.' && index < input.length() && input.charAt(index) == '.') {
                    index++;
                    while (index < input.length() && digit(input.charAt(index))) index++;
                }
                tokens.add(input.substring(start, index));
            } else if (symbol == '\'') {
                index = stringEnd(input, index);
                tokens.add(input.substring(start, index));
            } else if (symbol == ';') {
                // Допускается только один завершающий разделитель и обычное SQL-пространство после него.
                if (!input.substring(index).chars().allMatch(ch -> " \t\r\n\f".indexOf(ch) >= 0)) throw rejected();
                break;
            } else {
                if ("(),.*+-/%=<>!".indexOf(symbol) < 0) throw rejected();
                if (symbol == '(' && ++depth > maxDepth || symbol == ')' && --depth < 0) throw rejected();
                if (index < input.length()) {
                    String pair = input.substring(start, index + 1);
                    if (pair.equals("--") || pair.equals("/*")) throw rejected();
                    if (pair.equals("<=") || pair.equals(">=") || pair.equals("<>") || pair.equals("!=")) index++;
                }
                tokens.add(input.substring(start, index));
            }
        }
        if (depth != 0 || tokens.isEmpty()) throw rejected();
        return tokens;
    }

    static String name(String value) {
        if (value == null || !NAME.matcher(value).matches()) throw rejected();
        return value.toLowerCase(Locale.ROOT);
    }

    private static int stringEnd(String input, int index) {
        while (index < input.length()) {
            char symbol = input.charAt(index++);
            if (symbol == '\\' || Character.isISOControl(symbol)) throw rejected();
            if (symbol == '\'') {
                if (index != input.length() && input.charAt(index) == '\'') index++;
                else return index;
            }
        }
        throw rejected();
    }

    private static boolean letter(char symbol) {
        return symbol == '_' || symbol >= 'A' && symbol <= 'Z' || symbol >= 'a' && symbol <= 'z';
    }

    private static boolean digit(char symbol) { return symbol >= '0' && symbol <= '9'; }

    static IllegalArgumentException rejected() { return new IllegalArgumentException("unsupported_query"); }
}
