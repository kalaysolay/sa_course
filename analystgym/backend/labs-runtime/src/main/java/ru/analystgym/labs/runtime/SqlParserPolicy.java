package ru.analystgym.labs.runtime;

import static ru.analystgym.labs.runtime.SqlParserTokens.name;
import static ru.analystgym.labs.runtime.SqlParserTokens.rejected;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.sf.jsqlparser.expression.*;
import net.sf.jsqlparser.expression.operators.arithmetic.*;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.*;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.ParseException;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.*;

/** Разрешает только подмножество SELECT на основании всего дерева и всех исходных токенов. */
final class SqlParserPolicy {
    private static final Set<Class<?>> BINARY = Set.of(EqualsTo.class, NotEqualsTo.class, GreaterThan.class,
            GreaterThanEquals.class, MinorThan.class, MinorThanEquals.class, AndExpression.class, OrExpression.class,
            Addition.class, Subtraction.class, Multiplication.class, Division.class, Modulo.class);
    private static final Set<String> FUNCTIONS = Set.of("count", "sum", "avg", "min", "max", "coalesce", "nullif",
            "lower", "upper", "length", "trim", "abs", "round");
    private static final Set<String> TYPES = Set.of("integer", "bigint", "numeric", "text", "boolean", "date");

    private final Set<String> relations;
    private final int maxTokens;
    private final int maxDepth;
    private final List<String> covered = new ArrayList<>();

    private SqlParserPolicy(Set<String> relations, int maxTokens, int maxDepth) {
        this.relations = relations;
        this.maxTokens = maxTokens;
        this.maxDepth = maxDepth;
    }

    static boolean permits(String input, Set<String> relations, int maxTokens, int maxDepth) {
        try {
            var original = SqlParserTokens.read(input, maxTokens, maxDepth);
            var parser = CCJSqlParserUtil.newParser(input).withAllowComplexParsing(true).withUnsupportedStatements(false);
            parser.setErrorRecovery(false);
            var statement = parser.Statement();
            if (!parser.getParseErrors().isEmpty() || parser.getNextToken().kind != CCJSqlParserConstants.EOF
                    || !(statement instanceof Select select)) return false;
            var policy = new SqlParserPolicy(relations, maxTokens, maxDepth);
            policy.select(select, policy.relations, Set.of(), 0);
            // Если новый модификатор не представлен в разрешённом обходе, его исходные токены не совпадут.
            return policy.covered.equals(original);
        } catch (ParseException | IllegalArgumentException failure) {
            return false;
        }
    }

    private void select(Select statement, Set<String> inheritedRelations, Set<String> outer, int depth) {
        checkDepth(depth);
        Set<String> tables = commonTables(statement, inheritedRelations, depth);
        switch (statement) {
            case PlainSelect query -> plain(query, tables, outer, depth);
            case ParenthesedSelect nested -> {
                token("(");
                select(nested.getSelect(), tables, outer, depth + 1);
                token(")");
            }
            case SetOperationList compound -> compound(compound, tables, outer, depth);
            default -> throw rejected();
        }
    }

    private Set<String> commonTables(Select statement, Set<String> inherited, int depth) {
        if (empty(statement.getWithItemsList())) return inherited;
        var tables = new HashSet<>(inherited);
        var defined = new HashSet<String>();
        token("with");
        for (var item : statement.getWithItemsList()) {
            if (item.isRecursive() || item.getSelect() == null || !empty(item.getWithItemList())) throw rejected();
            String alias = name(item.getAliasName());
            if (!defined.add(alias)) throw rejected();
            if (defined.size() > 1) token(",");
            token(alias);
            token("as");
            select(item.getSelect(), Set.copyOf(tables), Set.of(), depth + 1);
            tables.add(alias);
        }
        return tables;
    }

    private void plain(PlainSelect query, Set<String> tables, Set<String> outer, int depth) {
        var local = new HashSet<String>();
        if (query.getFromItem() != null) local.add(fromName(query.getFromItem(), tables));
        if (query.getJoins() != null) {
            for (var join : query.getJoins()) {
                if (!local.add(fromName(join.getFromItem(), tables))) throw rejected();
            }
        }
        var visible = new HashSet<>(outer);
        visible.addAll(local);

        token("select");
        if (query.getDistinct() != null) token("distinct");
        var projections = query.getSelectItems();
        if (empty(projections)) throw rejected();
        for (int index = 0; index < projections.size(); index++) {
            if (index > 0) token(",");
            var projection = projections.get(index);
            expression(projection.getExpression(), tables, visible, depth + 1);
            alias(projection.getAlias());
        }
        if (query.getFromItem() != null) {
            token("from");
            from(query.getFromItem(), tables, depth);
        }
        if (query.getJoins() != null) {
            for (var join : query.getJoins()) join(join, tables, visible, depth);
        }
        clause("where", query.getWhere(), tables, visible, depth);
        if (query.getGroupBy() != null) {
            token("group");
            token("by");
            expressions(query.getGroupBy().getGroupByExpressionList(), tables, visible, depth);
        }
        clause("having", query.getHaving(), tables, visible, depth);
        tail(query, tables, visible, depth);
    }

    private void compound(SetOperationList query, Set<String> tables, Set<String> outer, int depth) {
        var parts = query.getSelects();
        var operations = query.getOperations();
        if (empty(parts) || parts.size() != operations.size() + 1) throw rejected();
        select(parts.getFirst(), tables, outer, depth + 1);
        for (int i = 0; i < operations.size(); i++) {
            if (!(operations.get(i) instanceof UnionOp union)) throw rejected();
            token("union");
            if (union.isAll()) token("all");
            select(parts.get(i + 1), tables, outer, depth + 1);
        }
        tail(query, tables, outer, depth);
    }

    private void tail(Select query, Set<String> tables, Set<String> visible, int depth) {
        if (!empty(query.getOrderByElements())) {
            token("order");
            token("by");
            for (int i = 0; i < query.getOrderByElements().size(); i++) {
                if (i != 0) token(",");
                var order = query.getOrderByElements().get(i);
                expression(order.getExpression(), tables, visible, depth + 1);
                if (order.isAscDescPresent()) token(order.isAsc() ? "asc" : "desc");
                if (order.getNullOrdering() != null) {
                    token("nulls");
                    token(order.getNullOrdering() == OrderByElement.NullOrdering.NULLS_FIRST ? "first" : "last");
                }
            }
        }
        if (query.getLimit() != null) {
            token("limit");
            rowBound(query.getLimit().getRowCount());
        }
        if (query.getOffset() != null) {
            token("offset");
            rowBound(query.getOffset().getOffset());
        }
    }

    private void rowBound(Expression bound) {
        if (!(bound instanceof LongValue number)) throw rejected();
        token(number.toString());
    }

    private static String fromName(FromItem item, Set<String> tables) {
        if (item instanceof Table table) {
            String relation = name(table.getFullyQualifiedName());
            if (!tables.contains(relation)) throw rejected();
            return item.getAlias() == null ? relation : name(item.getAlias().getName());
        }
        if (item instanceof ParenthesedSelect && item.getAlias() != null) return name(item.getAlias().getName());
        throw rejected();
    }

    private void from(FromItem item, Set<String> tables, int depth) {
        if (item instanceof Table table) token(name(table.getFullyQualifiedName()));
        else if (item instanceof ParenthesedSelect nested) select(nested, tables, Set.of(), depth + 1);
        else throw rejected();
        alias(item.getAlias());
    }

    private void join(Join join, Set<String> tables, Set<String> visible, int depth) {
        if (join.isCross()) token("cross");
        else if (join.isLeft()) token("left");
        else if (join.isRight()) token("right");
        else if (join.isFull()) token("full");
        else if (join.isInner()) token("inner");
        if (join.isOuter()) token("outer");
        token("join");
        from(join.getFromItem(), tables, depth);
        if (join.isCross()) return;
        if (!empty(join.getOnExpressions())) {
            if (join.getOnExpressions().size() != 1) throw rejected();
            clause("on", join.getOnExpressions().iterator().next(), tables, visible, depth);
        } else if (!empty(join.getUsingColumns())) {
            token("using");
            token("(");
            expressions(join.getUsingColumns(), tables, Set.of(), depth);
            token(")");
        } else throw rejected();
    }

    private void alias(Alias alias) {
        if (alias != null) {
            if (alias.isUseAs()) token("as");
            token(name(alias.getName()));
        }
    }

    private void clause(String prefix, Expression value, Set<String> tables, Set<String> visible, int depth) {
        if (value != null) {
            token(prefix);
            expression(value, tables, visible, depth + 1);
        }
    }

    private void expressions(List<? extends Expression> list, Set<String> tables, Set<String> visible, int depth) {
        if (empty(list)) throw rejected();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) token(",");
            expression(list.get(i), tables, visible, depth + 1);
        }
    }

    private void expression(Expression value, Set<String> tables, Set<String> visible, int depth) {
        checkDepth(depth);
        if (value == null) throw rejected();
        switch (value) {
            case Column column -> {
                qualifier(column.getTable(), visible);
                token(name(column.getColumnName()));
            }
            case AllTableColumns all -> {
                qualifier(all.getTable(), visible);
                token("*");
            }
            case AllColumns all -> token("*");
            case LongValue number -> token(number.toString());
            case DoubleValue number -> token(number.toString());
            case BooleanValue flag -> token(flag.toString().toLowerCase(Locale.ROOT));
            case StringValue text -> {
                if (text.getPrefix() != null) throw rejected();
                token(text.toString());
            }
            case NullValue nil -> token("null");
            case DateTimeLiteralExpression literal -> {
                if (!literal.getType().name().equals("DATE")) throw rejected();
                token("date");
                token(literal.getValue());
            }
            case ParenthesedExpressionList<?> list -> {
                token("(");
                expressions(list, tables, visible, depth);
                token(")");
            }
            case ParenthesedSelect nested -> select(nested, tables, visible, depth + 1);
            case SignedExpression sign -> {
                if (sign.getSign() != '+' && sign.getSign() != '-') throw rejected();
                token(String.valueOf(sign.getSign()));
                expression(sign.getExpression(), tables, visible, depth + 1);
            }
            case NotExpression not -> {
                token("not");
                expression(not.getExpression(), tables, visible, depth + 1);
            }
            case ExistsExpression exists -> {
                not(exists.isNot());
                token("exists");
                expression(exists.getRightExpression(), tables, visible, depth + 1);
            }
            case IsNullExpression test -> {
                expression(test.getLeftExpression(), tables, visible, depth + 1);
                token("is");
                not(test.isNot());
                token("null");
            }
            case Between range -> {
                expression(range.getLeftExpression(), tables, visible, depth + 1);
                not(range.isNot());
                token("between");
                expression(range.getBetweenExpressionStart(), tables, visible, depth + 1);
                token("and");
                expression(range.getBetweenExpressionEnd(), tables, visible, depth + 1);
            }
            case InExpression in -> {
                expression(in.getLeftExpression(), tables, visible, depth + 1);
                not(in.isNot());
                token("in");
                expression(in.getRightExpression(), tables, visible, depth + 1);
            }
            case LikeExpression like -> {
                expression(like.getLeftExpression(), tables, visible, depth + 1);
                not(like.isNot());
                token("like");
                expression(like.getRightExpression(), tables, visible, depth + 1);
            }
            case BinaryExpression binary -> {
                if (!BINARY.contains(binary.getClass())) throw rejected();
                expression(binary.getLeftExpression(), tables, visible, depth + 1);
                token(binary.getStringExpression().toLowerCase(Locale.ROOT));
                expression(binary.getRightExpression(), tables, visible, depth + 1);
            }
            case Function call -> function(call, tables, visible, depth);
            case CaseExpression cases -> cases(cases, tables, visible, depth);
            case CastExpression cast -> cast(cast, tables, visible, depth);
            default -> throw rejected();
        }
    }

    private void function(Function call, Set<String> tables, Set<String> visible, int depth) {
        String label = name(call.getName());
        if (!FUNCTIONS.contains(label) || call.getMultipartName().size() != 1) throw rejected();
        token(label);
        token("(");
        if (call.isDistinct()) token("distinct");
        if (call.isAllColumns() && empty(call.getParameters())) token("*");
        else expressions(call.getParameters(), tables, visible, depth);
        token(")");
    }

    private void cases(CaseExpression cases, Set<String> tables, Set<String> visible, int depth) {
        token("case");
        if (cases.getSwitchExpression() != null) expression(cases.getSwitchExpression(), tables, visible, depth + 1);
        for (var branch : cases.getWhenClauses()) {
            clause("when", branch.getWhenExpression(), tables, visible, depth);
            clause("then", branch.getThenExpression(), tables, visible, depth);
        }
        clause("else", cases.getElseExpression(), tables, visible, depth);
        token("end");
    }

    private void cast(CastExpression cast, Set<String> tables, Set<String> visible, int depth) {
        if (!cast.isUseCastKeyword() || cast.getColDataType() == null) throw rejected();
        String type = name(cast.getColDataType().getDataType());
        if (!TYPES.contains(type)) throw rejected();
        token("cast");
        token("(");
        expression(cast.getLeftExpression(), tables, visible, depth + 1);
        token("as");
        token(type);
        token(")");
    }

    private void qualifier(Table table, Set<String> visible) {
        if (table != null) {
            String label = name(table.getFullyQualifiedName());
            if (!visible.contains(label)) throw rejected();
            token(label);
            token(".");
        }
    }

    private void not(boolean negated) { if (negated) token("not"); }

    private void token(String token) {
        if (covered.size() >= maxTokens) throw rejected();
        covered.add(token);
    }

    private void checkDepth(int depth) { if (depth > maxDepth) throw rejected(); }

    private static boolean empty(Collection<?> items) { return items == null || items.isEmpty(); }
}
