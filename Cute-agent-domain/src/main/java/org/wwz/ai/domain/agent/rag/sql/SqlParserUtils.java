package org.wwz.ai.domain.agent.rag.sql;



import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.calcite.avatica.util.Casing;
import org.apache.calcite.sql.*;
import org.apache.calcite.sql.fun.SqlLikeOperator;
import org.apache.calcite.sql.parser.SqlParseException;
import org.apache.calcite.sql.parser.SqlParser;
import org.apache.calcite.sql.util.SqlBasicVisitor;
import org.apache.calcite.sql.validate.SqlConformanceEnum;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.rag.model.sql.*;
import org.wwz.ai.domain.agent.rag.sql.dialect.ClickHouseCustomSqlDialect;
import org.wwz.ai.domain.agent.rag.sql.dialect.MysqlCustomSqlDialect;
import org.wwz.ai.domain.agent.rag.sql.dialect.SqlDialectUtil;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NL2SQL 的 SQL 解析与结构化工具。
 * <p>
 * 基于 Calcite 解析 MySQL/ClickHouse 方言，把查询拆成表、列、过滤条件和聚合信息，
 * 供问数结果转换与安全校验复用；本类不负责执行 SQL。
 */
@Slf4j
public class SqlParserUtils {

    public static final String DOT = "\\.";

    public static final String OR = "OR";
    public static final String AND = "AND";

    private SqlParserUtils() {
        throw new IllegalStateException("Utility class");
    }

    private static SqlParser.Config parserConfig(@NonNull String dialectString) {
        // 方言只影响解析器配置和少量语法兼容，不改变后续统一的 SqlModel 结构。
        if (isClickHouseDialect(dialectString)) {
            return ClickHouseCustomSqlDialect.DEFAULT.configureParser(SqlParser.config())
                    .withConformance(SqlConformanceEnum.LENIENT);
        }
        return MysqlCustomSqlDialect.DEFAULT.configureParser(SqlParser.config())
                .withConformance(SqlConformanceEnum.MYSQL_5);
    }

    private static boolean isClickHouseDialect(String dialectString) {
        return StringUtils.equalsIgnoreCase("clickhouse", StringUtils.trimToEmpty(dialectString));
    }

    public static SqlParser.Config parserConfigWithoutQuoted(@NonNull String dialectString) {
        return parserConfig(dialectString)
                .withQuotedCasing(Casing.UNCHANGED)
                .withUnquotedCasing(Casing.UNCHANGED)
                .withCaseSensitive(false);
    }

    public static boolean isSelectSql(String sql, String dialect) {
        SqlParser parser = SqlParser.create(sql, parserConfigWithoutQuoted(dialect));
        try {
            SqlNode node = parser.parseStmt();
            return isSelectNode(node);
        } catch (SqlParseException e) {
            log.error("sql parse error:", e);
            return false;
        }
    }

    public static boolean isAggregator(SqlBasicCall sqlBasicCall) {
        HasAggVisitor aggVisitor = new HasAggVisitor();
        sqlBasicCall.accept(aggVisitor);
        return aggVisitor.isAgg();
    }

    private static List<ModelColumn> parseSelectColumn(SqlSelect select, String dialect) {
        List<ModelColumn> list = new ArrayList<>(16);
        select.getSelectList().forEach(colum -> {
            ModelColumn modelColumn = new ModelColumn();
            if (SqlKind.AS.equals(colum.getKind())) {
                SqlBasicCall basicCall = (SqlBasicCall) colum;
                SqlNode leftNode = basicCall.getOperandList().get(0);
                if (leftNode instanceof SqlBasicCall) {
                    SqlBasicCall leftNodeCall = (SqlBasicCall) leftNode;
                    modelColumn.setAggregator(isAggregator(leftNodeCall));
                    if (SqlKind.OTHER_FUNCTION.equals(leftNode.getKind())) {
                        modelColumn.setFunctionName(leftNodeCall.getOperator().getName());
                        List<String> functionArgList = new ArrayList<>();
                        for (SqlNode sqlNode : leftNodeCall.getOperandList()) {
                            functionArgList.add(sqlNode.toString());
                        }
                        modelColumn.setFunctionArgList(functionArgList);
                    }
                }
                modelColumn.setColumnKind(leftNode.getKind().name());
                if (SqlKind.IDENTIFIER.equals(leftNode.getKind())) {
                    modelColumn.setColumnName(leftNode.toString());
                } else {
                    modelColumn.setColumnName(toSqlString(leftNode, dialect));
                }
                modelColumn.setColumnAlias(basicCall.getOperandList().get(1).toString());
            } else if (SqlKind.IDENTIFIER.equals(colum.getKind())) {
                modelColumn.setColumnName(colum.toString());
                modelColumn.setColumnKind(SqlKind.IDENTIFIER.name());
                SqlIdentifier identifier = (SqlIdentifier) colum;
                if (identifier.isStar()) {
                    modelColumn.setStar(true);
                    if (identifier.names.size() > 1) {
                        modelColumn.setTableAlias(identifier.names.get(0));
                    }
                } else {
                    String[] split = colum.toString().split(DOT);
                    modelColumn.setColumnAlias(split[split.length - 1]);
                }
            } else {
                modelColumn.setColumnName(toSqlString(colum, dialect));
                modelColumn.setColumnKind(colum.getKind().name());
            }
            list.add(modelColumn);
        });
        return list;
    }


    private static boolean isSelectNode(SqlNode node) {
        SqlNode queryNode = unwrapQueryNode(node);
        return queryNode != null
                && (queryNode.getKind() == SqlKind.SELECT || queryNode.getKind() == SqlKind.UNION);
    }

    private static SqlNode unwrapQueryNode(SqlNode node) {
        if (node instanceof SqlOrderBy) {
            return unwrapQueryNode(((SqlOrderBy) node).query);
        }
        if (node instanceof SqlWith) {
            return unwrapQueryNode(((SqlWith) node).body);
        }
        return node;
    }

    private static SqlSelect findSelectNode(SqlNode node) {
        SqlNode queryNode = unwrapQueryNode(node);
        if (queryNode instanceof SqlSelect) {
            return (SqlSelect) queryNode;
        }
        if (queryNode != null && SqlKind.UNION.equals(queryNode.getKind())) {
            SqlBasicCall unionNode = (SqlBasicCall) queryNode;
            return findSelectNode(unionNode.getOperandList().get(unionNode.operandCount() - 1));
        }
        return null;
    }

    private static FromTable singleFromTable(SqlNode from) {
        FromTable table = new FromTable();
        if (SqlKind.AS.equals(from.getKind())) {
            SqlBasicCall basicCall = (SqlBasicCall) from;
            SqlNode tableNode = basicCall.getOperandList().get(0);
            if (isSelectNode(tableNode)) {
                table.setFromTableType(FromTableType.INNER_SQL);
            }
            table.setTableName(tableNode.toString());
            table.setTableAlias(basicCall.getOperandList().get(1).toString());
        } else {
            table.setFromTableType(FromTableType.TABLE);
            table.setTableName(from.toString());
        }
        return table;
    }

    /**
     * 收集 JOIN 条件里的列标识（保留 {@code 别名.列名} 形态）。
     * <p>Calcite 的 {@code toString()} 会把条件压成 {@code =($0, $3)} 这种序号形式，
     * 无法反推列名；这里在 AST 还没丢信息时先取一次。</p>
     */
    private static List<String> collectIdentifiers(SqlNode condition) {
        List<String> names = new ArrayList<>();
        if (condition == null) {
            return names;
        }
        condition.accept(new SqlBasicVisitor<Void>() {
            @Override
            public Void visit(SqlIdentifier identifier) {
                if (!identifier.isStar()) {
                    names.add(identifier.toString());
                }
                return null;
            }
        });
        return names;
    }

    public static WhereCondition parseSelectWhere(SqlNode node, String dialect) {
        WhereCondition whereCondition = new WhereCondition();
        SqlKind kind = node.getKind();
        if (node instanceof SqlBasicCall) {
            SqlBasicCall call = (SqlBasicCall) node;
            switch (kind) {
                case AND:
                case OR:
                    List<WhereCondition> whereConditionList = new ArrayList<>(call.getOperandList().size());
                    for (SqlNode operand : call.getOperandList()) {
                        whereConditionList.add(parseSelectWhere(operand, dialect));
                    }
                    whereCondition.setOperator(call.getOperator().getName());
                    whereCondition.setConditionList(whereConditionList);
                    break;
                case GREATER_THAN:
                case LESS_THAN:
                case GREATER_THAN_OR_EQUAL:
                case LESS_THAN_OR_EQUAL:
                case EQUALS:
                case NOT_EQUALS:
                case RLIKE:
                    // fall through: 取反判断与操作数处理统一交给 LIKE / IN 段
                case LIKE:
                    if (call.getOperator() instanceof SqlLikeOperator && ((SqlLikeOperator) call.getOperator()).isNegated()) {
                        whereCondition.setNegaed(true);
                    }
                    // fall through: 与 IN / BETWEEN 共用操作数处理
                case IN:
                case NOT_IN:
                case IS_NULL:
                case IS_NOT_NULL:
                case BETWEEN:
                    SqlOperator comparison = call.getOperator();
                    whereCondition.setComparison(comparison.getName());
                    whereCondition.setComparisonType(comparison.getKind().toString());
                    List<SqlNode> operandList = call.getOperandList();
                    SqlNode leftNode = operandList.get(0);
                    if (SqlKind.IDENTIFIER.equals(leftNode.getKind())) {
                        whereCondition.setIdentifier(leftNode.toString());
                    } else if (SqlKind.LITERAL.equals(leftNode.getKind())) {
                        whereCondition.setIdentifier(((SqlLiteral) leftNode).toValue());
                    } else {
                        whereCondition.setIdentifier(toSqlString(leftNode, dialect));
                    }
                    whereCondition.setIdentifierKind(leftNode.getKind().name());
                    if (operandList.size() > 1) {
                        SqlNode rightNode = operandList.get(1);
                        whereCondition.setValueKind(rightNode.getKind().name());
                        if (rightNode instanceof SqlNodeList) {
                            List<String> valueList = new ArrayList<>();
                            for (SqlNode sqlNode : ((SqlNodeList) rightNode).getList()) {
                                if (SqlKind.LITERAL.equals(sqlNode.getKind())) {
                                    SqlLiteral rightValue = (SqlLiteral) sqlNode;
                                    whereCondition.setNumericValue(SqlLiteralUtil.isNumericValue(rightValue.getTypeName()));
                                    valueList.add(rightValue.toValue());
                                } else {
                                    valueList.add(toSqlString(rightNode, dialect));
                                }
                            }
                            whereCondition.setValueList(valueList);
                        } else {
                            if (SqlKind.LITERAL.equals(rightNode.getKind())) {
                                SqlLiteral rightValue = (SqlLiteral) rightNode;
                                whereCondition.setNumericValue(SqlLiteralUtil.isNumericValue(rightValue.getTypeName()));
                                whereCondition.setValue(rightValue.toValue());
                            } else if (SqlKind.IDENTIFIER.equals(rightNode.getKind())) {
                                whereCondition.setValue(rightNode.toString());
                            } else {
                                whereCondition.setValue(toSqlString(rightNode, dialect));
                            }
                        }
                        if (operandList.size() > 2) {
                            SqlNode thirdNode = operandList.get(2);
                            String secondValue;
                            whereCondition.setSecondValueKind(thirdNode.getKind().name());
                            if (SqlKind.LITERAL.equals(thirdNode.getKind())) {
                                secondValue = ((SqlLiteral) thirdNode).toValue();
                            } else {
                                secondValue = toSqlString(thirdNode, dialect);
                            }
                            whereCondition.setValueList(Arrays.asList(whereCondition.getValue(), secondValue));
                            whereCondition.setValue(null);
                        }
                    }
                    break;
                default:
                    whereCondition.setComparisonType(node.getKind().toString());
                    whereCondition.setValue(toSqlString(node, dialect));
            }
        } else {
            whereCondition.setComparisonType(node.getKind().toString());
            whereCondition.setIdentifier(toSqlString(node, dialect));
        }
        return whereCondition;
    }

    public static String toSqlString(SqlNode sqlNode, String dialect) {
        final String ba = "BETWEEN ASYMMETRIC";
        String sql = sqlNode.toSqlString(SqlDialectUtil.fromDialectString(dialect)).toString();
        if (StringUtils.containsIgnoreCase(sql, ba)) {
            return sql.replace(ba, "BETWEEN");
        }
        return sql;
    }

    private static FromTable parseSelectFromTable(SqlNode from) {
        // 递归把 JOIN、子查询和 UNION 统一折叠为 FromTable 链，后续问数逻辑不需要再依赖 Calcite AST。
        if (from == null) {
            return null;
        }
        if (SqlKind.IDENTIFIER.equals(from.getKind())) {
            return singleFromTable(from);
        }
        List<FromTable> parseList = new ArrayList<>();
        if(SqlKind.AS.equals(from.getKind())){
            SqlBasicCall basicCall = (SqlBasicCall) from;
            SqlNode tableNode = basicCall.getOperandList().get(0);
            SqlSelect selectNode = findSelectNode(tableNode);
            if (selectNode == null || selectNode.getFrom() == null) {
                // 子查询没有 FROM（如 SELECT 1）时不能解引用 null；按别名表返回即可。
                return singleFromTable(from);
            }
            parseList.add(parseSelectFromTable(selectNode.getFrom()));
            // AS 分支已经解析过子查询的 FROM，继续 accept 会把同一段再解析一次。
            Collections.reverse(parseList);
            return parseList.get(0);
        }

        from.accept(new SqlBasicVisitor<String>() {
            @Override
            public String visit(SqlCall call) {
                SqlKind kind = call.getKind();
                if (SqlKind.JOIN.equals(kind)) {
                    SqlJoin join = (SqlJoin) call;

                    SqlNode right = join.getRight();
                    FromTable rightTable = singleFromTable(right);
                    rightTable.setJoinType(join.getJoinType());
                    if (join.getCondition() != null) {
                        rightTable.setCondition(join.getCondition().toString());
                        rightTable.setConditionIdentifiers(collectIdentifiers(join.getCondition()));
                    }
                    rightTable.setJoinConditionType(join.getConditionType());
                    if (CollectionUtils.isNotEmpty(parseList)) {
                        rightTable.setRightTable(parseList.get(parseList.size() - 1));
                    }
                    rightTable.setFromTableType(FromTableType.JOIN_SQL);
                    parseList.add(rightTable);
                    if (!join.getLeft().getKind().equals(SqlKind.JOIN)) {
                        SqlNode left = join.getLeft();
                        FromTable leftTable = singleFromTable(left);
                        leftTable.setRightTable(parseList.get(parseList.size() - 1));
                        parseList.add(leftTable);
                    }
                }
                if (SqlKind.UNION.equals(kind)) {
                    SqlNode leftNode = call.getOperandList().get(0);
                    parseList.add(singleFromTable(leftNode));
                }
                if(SqlKind.SELECT.equals(kind)){
                    SqlSelect selectNode = (SqlSelect) call;
                    parseList.add(parseSelectFromTable(selectNode.getFrom()));
                }
                return call.getOperator().acceptCall(this, call);
            }
        });
        Collections.reverse(parseList);
        // 不认识的 FROM 形态不会命中任何分支；退化为单表描述，避免直接越界。
        return parseList.isEmpty() ? singleFromTable(from) : parseList.get(0);
    }

    private static FromTable parseQueryFromTable(SqlNode queryNode) {
        return parseQueryFromTable(queryNode, new HashMap<>(), new HashSet<>());
    }

    private static FromTable parseQueryFromTable(SqlNode queryNode, Map<String, SqlNode> cteQueries) {
        return parseQueryFromTable(queryNode, cteQueries, new HashSet<>());
    }

    private static FromTable parseQueryFromTable(SqlNode queryNode,
                                                 Map<String, SqlNode> cteQueries,
                                                 Set<String> expandingCtes) {
        // CTE 的 FROM 可能只指向 CTE 名称，沿引用链回溯到物理模型表，供问数模型匹配使用。
        if (queryNode instanceof SqlOrderBy) {
            return parseQueryFromTable(((SqlOrderBy) queryNode).query, cteQueries, expandingCtes);
        }
        if (queryNode instanceof SqlWith) {
            Map<String, SqlNode> nestedCteQueries = new HashMap<>(cteQueries);
            SqlWith with = (SqlWith) queryNode;
            for (SqlNode withItemNode : with.withList) {
                SqlWithItem withItem = (SqlWithItem) withItemNode;
                nestedCteQueries.put(identifierKey(withItem.name), withItem.query);
            }
            return parseQueryFromTable(with.body, nestedCteQueries, expandingCtes);
        }
        if (queryNode instanceof SqlSelect) {
            SqlSelect select = (SqlSelect) queryNode;
            SqlNode from = select.getFrom();
            if (from instanceof SqlIdentifier) {
                String key = identifierKey((SqlIdentifier) from);
                SqlNode cteQuery = cteQueries.get(key);
                if (cteQuery != null) {
                    return parseCteQuery(key, cteQuery, cteQueries, expandingCtes, from);
                }
            }
            if (from instanceof SqlBasicCall && SqlKind.AS.equals(from.getKind())) {
                SqlNode source = ((SqlBasicCall) from).getOperandList().get(0);
                if (source instanceof SqlIdentifier) {
                    String key = identifierKey((SqlIdentifier) source);
                    SqlNode cteQuery = cteQueries.get(key);
                    if (cteQuery != null) {
                        return parseCteQuery(key, cteQuery, cteQueries, expandingCtes, from);
                    }
                }
            }
            return from == null ? null : parseSelectFromTable(from);
        }
        if (queryNode != null && SqlKind.UNION.equals(queryNode.getKind())) {
            SqlBasicCall unionNode = (SqlBasicCall) queryNode;
            return parseQueryFromTable(
                    unionNode.getOperandList().get(unionNode.operandCount() - 1),
                    cteQueries,
                    expandingCtes
            );
        }
        return null;
    }

    /**
     * 展开 CTE 引用。递归 CTE 会再次引用自身，必须记录正在展开的名字并在重入时停止，
     * 否则同一 map 反复递归会栈溢出。
     */
    private static FromTable parseCteQuery(String key,
                                           SqlNode cteQuery,
                                           Map<String, SqlNode> cteQueries,
                                           Set<String> expandingCtes,
                                           SqlNode fallbackFrom) {
        if (!expandingCtes.add(key)) {
            return parseSelectFromTable(fallbackFrom);
        }
        try {
            return parseQueryFromTable(cteQuery, cteQueries, expandingCtes);
        } finally {
            expandingCtes.remove(key);
        }
    }

    private static String identifierKey(SqlIdentifier identifier) {
        return StringUtils.lowerCase(identifier.names.get(identifier.names.size() - 1));
    }

    private static List<DataOrderBy> parseSelectOrderBy(SqlNodeList nodeList, String dialect) {
        List<DataOrderBy> list = new ArrayList<>();
        for (SqlNode node : nodeList) {
            DataOrderBy orderBy = new DataOrderBy();
            if (SqlKind.DESCENDING.equals(node.getKind())) {
                SqlBasicCall nodeCall = (SqlBasicCall) node;
                SqlOperator operator = nodeCall.getOperator();
                orderBy.setOrderType(OrderByType.valueOf(operator.getName()));
                SqlNode leftNode = nodeCall.getOperandList().get(0);
                if (SqlKind.IDENTIFIER.equals(leftNode.getKind())) {
                    orderBy.setColumnName(leftNode.toString());
                } else {
                    orderBy.setColumnName(toSqlString(leftNode, dialect));
                }
            } else if (SqlKind.IDENTIFIER.equals(node.getKind())) {
                orderBy.setOrderType(OrderByType.ASC);
                orderBy.setColumnName(node.toString());
            } else {
                orderBy.setOrderType(OrderByType.ASC);
                orderBy.setColumnName(toSqlString(node, dialect));
            }
            list.add(orderBy);

        }
        return list;
    }


    private static String cleanSql(String sql) {
        String semicolon = ";";
        if (StringUtils.endsWith(sql, semicolon)) {
            sql = StringUtils.substringBeforeLast(sql, semicolon);
        }
        return sql;
    }

    private static String hintParse(SqlModel sqlModel, String sql) {
        String regex = "(/\\*\\+)(.*?)(\\*/)";
        Pattern pattern = Pattern.compile(regex, Pattern.DOTALL);
        Matcher matcher = pattern.matcher(sql);
        if (matcher.find()) {
            return matcher.replaceAll("$1" + SqlModel.HINT_TAG + "$3");
        }
        return sql;
    }

    public static SqlModel parseSelectSql(String sql, String dialect) throws SqlParseException {
        log.debug("待解析sql:{}", sql);
        // 先清理结尾分号并隐藏 hint，再验证查询类型；这样模型只接收 SELECT 结构，hint 仍可在执行阶段恢复。
        sql = cleanSql(sql);
        SqlModel sqlModel = new SqlModel();
        sql = hintParse(sqlModel, sql);

        if (!isSelectSql(sql, dialect)) {
            throw new RuntimeException("请检查sql是否正确");
        }


        sqlModel.setDialect(dialect);
        SqlNode sqlNode = SqlParser.create(sql, parserConfigWithoutQuoted(dialect)).parseQuery();
        SqlSelect selectNode = null;
        if (SqlKind.SELECT.equals(sqlNode.getKind())) {
            selectNode = (SqlSelect) sqlNode;
            if (selectNode.getFetch() != null) {
                sqlModel.setFetch(selectNode.getFetch().toString());
            }
        }
        if (SqlKind.ORDER_BY.equals(sqlNode.getKind())) {
            SqlOrderBy orderBy = (SqlOrderBy) sqlNode;
            selectNode = findSelectNode(orderBy.query);
            List<DataOrderBy> orderByList = parseSelectOrderBy(orderBy.orderList, dialect);
            sqlModel.setOrderByList(orderByList);
            if (orderBy.fetch != null) {
                sqlModel.setFetch(orderBy.fetch.toString());
            }
        }
        if (SqlKind.UNION.equals(sqlNode.getKind())) {
            SqlBasicCall unionNode = (SqlBasicCall) sqlNode;
            selectNode = findSelectNode(unionNode.getOperandList().get(unionNode.operandCount() - 1));
        }
        if (selectNode == null) {
            selectNode = findSelectNode(sqlNode);
        }
        if (selectNode == null) {
            throw new RuntimeException("解析sql失败");
        }
        if (selectNode.getHaving() != null) {
            sqlModel.setHaving(selectNode.getHaving().toString());
        }

        List<ModelColumn> modelColumns = parseSelectColumn(selectNode, dialect);

        // 解析结果按列、来源、过滤、分组和排序分段填充，SqlModel 是查询转换层的稳定中间表示。
        sqlModel.setColumnList(modelColumns);
        FromTable fromTable = parseQueryFromTable(sqlNode);
        if (fromTable != null) {
            sqlModel.setFromTable(fromTable);
        }
        if (selectNode.getWhere() != null) {
            WhereCondition whereCondition = parseSelectWhere(selectNode.getWhere(), dialect);
            List<WhereCondition> whereConditionList = flattenConditions(whereCondition);
            sqlModel.setWhereConditionList(whereConditionList);
        }
        if (selectNode.getGroup() != null) {
            List<ModelColumn> groupList = new ArrayList<>();
            for (SqlNode groupByItem : selectNode.getGroup().getList()) {
                ModelColumn column = new ModelColumn();
                assert groupByItem != null;
                if (SqlKind.IDENTIFIER.equals(groupByItem.getKind())) {
                    column.setColumnName(groupByItem.toString());
                } else {
                    column.setColumnName(toSqlString(groupByItem, dialect));
                }
                column.setColumnKind(groupByItem.getKind().name());
                groupList.add(column);
            }
            sqlModel.setGroupList(groupList);
        }
        return sqlModel;
    }


    private static List<WhereCondition> flattenConditions(WhereCondition condition) {
        List<WhereCondition> flatConditions = new ArrayList<>();
        // AND 可以安全展开为独立条件；OR 必须保留整棵子树，否则会改变 SQL 的布尔语义。
        if (condition.getOperator() == null) {
            flatConditions.add(condition);
        } else {
            if (condition.getOperator().equalsIgnoreCase(AND)) {
                for (WhereCondition operand : condition.getConditionList()) {
                    flatConditions.addAll(flattenConditions(operand));
                }
            } else if (condition.getOperator().equalsIgnoreCase(OR)) {
                flatConditions.add(condition);
            }
        }
        return flatConditions;
    }


}
