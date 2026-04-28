package com.tduck.cloud.form.service.data;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.date.DateTime;
import cn.hutool.core.date.LocalDateTimeUtil;
import cn.hutool.core.map.MapUtil;
import cn.hutool.core.util.NumberUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.tduck.cloud.common.entity.BaseEntity;
import com.tduck.cloud.common.entity.SysBaseEntity;
import com.tduck.cloud.common.util.SecurityUtils;
import com.tduck.cloud.form.entity.UserFormDataEntity;
import com.tduck.cloud.form.entity.enums.FormDataSubmitStatusEnum;
import com.tduck.cloud.form.entity.struct.FormDataFilterStruct;
import com.tduck.cloud.form.mapper.UserFormDataMapper;
import com.tduck.cloud.form.request.QueryFormResultRequest;
import com.tduck.cloud.form.vo.FormDataTableVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;


/**
 * @author : wangqing
 * @description : 表单数据基础服务
 * @create :  2022/07/04 14:25
 **/
@Service
@Slf4j
public class FormDataMysqlService extends FormDataBaseService {

    @Autowired
    private UserFormDataMapper userFormDataMapper;

    @Autowired(required = false)
    private TduckMongoTemplate mongoTemplate;

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");


    @Override
    public Boolean valueExist(String formKey, String formItemId, Object value) {
        return userFormDataMapper.selectOriginalDataValueCount(formKey, formItemId, value) > 0;
    }

    @Override
    public Boolean syncSaveData(UserFormDataEntity result) {
        if (null == mongoTemplate) {
            return true;
        }
        mongoTemplate.save(convertDocument(result), result.getFormKey());
        return true;
    }


    @Override
    public Boolean asyncUpdateData(UserFormDataEntity result) {
        if (null == mongoTemplate) {
            return true;
        }
        mongoTemplate.updateById(convertDocument(result), result.getId(), result.getFormKey());
        return true;
    }

    @Override
    public void asyncDeleteData(List<String> idList, String formKey) {
        if (null == mongoTemplate) {
            return;
        }
        mongoTemplate.deleteByIds(idList, formKey);
    }


    @Override
    public FormDataTableVO search(QueryFormResultRequest request) {
        request.validateSqlInjection();
        if (StrUtil.isBlank(request.getFormKey()) || !request.getFormKey().matches("^[a-zA-Z0-9]+$")) {
            return new FormDataTableVO();
        }
        StringBuilder baseSql = new StringBuilder(" from fm_user_form_data where form_key = '").append(request.getFormKey()).append("'");
        
        StringBuilder whereBuilder = buildWhereConditions(request);
        baseSql.append(whereBuilder);

        StringBuilder countBuilder = new StringBuilder("select count(1)").append(baseSql);
        Long total = userFormDataMapper.selectCountBySql(countBuilder.toString());

        StringBuilder sqlBuilder = new StringBuilder("select *").append(baseSql);
        sqlBuilder.append(" ORDER BY id DESC");
        
        if (ObjectUtil.isNotNull(request.getCurrent()) && ObjectUtil.isNotNull(request.getSize())) {
            sqlBuilder.append(" limit ").append(request.getCurrent() * request.getSize()).append(",").append(request.getSize());
        }
        
        List<UserFormDataEntity> userFormDataEntities = userFormDataMapper.selectRowsBySql(sqlBuilder.toString());

        List<Map> maps = expandData(userFormDataEntities, request.getFilterFields());
        return new FormDataTableVO(maps, total);
    }


    /**
     * 构建筛选条件
     */
    private StringBuilder buildWhereConditions(QueryFormResultRequest request) {
        StringBuilder whereBuilder = new StringBuilder();
        
        if (ObjectUtil.isNotNull(request.getDataIds()) && !request.getDataIds().isEmpty()) {
            String ids = CollUtil.join(request.getDataIds(), ",");
            if (!ids.matches("^[\\d,]+$")) {
                throw new IllegalArgumentException("错误的参数");
            }
            whereBuilder.append(" and id in (").append(ids).append(")");
        }
        
        if (ObjectUtil.isNotNull(request.getSubmitStatus()) && request.getSubmitStatus() != FormDataSubmitStatusEnum.ALL) {
            FormDataSubmitStatusEnum status = request.getSubmitStatus();
            switch (status) {
                case COMPLETED:
                    whereBuilder.append(" and complete_time is not null");
                    break;
                case INCOMPLETE:
                    whereBuilder.append(" and complete_time is null");
                    break;
                case HAS_WECHAT:
                    whereBuilder.append(" and wx_open_id is not null");
                    break;
                case NO_WECHAT:
                    whereBuilder.append(" and wx_open_id is null");
                    break;
                case HAS_SUBMITTER:
                    whereBuilder.append(" and create_by is not null");
                    break;
                case NO_SUBMITTER:
                    whereBuilder.append(" and create_by is null");
                    break;
                default:
                    break;
            }
        }
        
        if (ObjectUtil.isNotNull(request.getBeginDateTime())) {
            whereBuilder.append(" and create_time >= '").append(request.getBeginDateTime().format(DATE_TIME_FORMATTER)).append("'");
        }
        if (ObjectUtil.isNotNull(request.getEndDateTime())) {
            whereBuilder.append(" and create_time <= '").append(request.getEndDateTime().format(DATE_TIME_FORMATTER)).append("'");
        }
        
        if (ObjectUtil.isNotNull(request.getFilter()) 
                && ObjectUtil.isNotNull(request.getFilter().getConditionList())
                && !request.getFilter().getConditionList().isEmpty()) {
            String filterSql = buildAdvancedFilterConditions(request.getFilter());
            whereBuilder.append(filterSql);
        }
        
        return whereBuilder;
    }

    /**
     * 构建高级筛选条件 SQL
     */
    private String buildAdvancedFilterConditions(FormDataFilterStruct filter) {
        StringBuilder filterBuilder = new StringBuilder();
        List<FormDataFilterStruct.Condition> conditionList = filter.getConditionList();
        FormDataFilterStruct.RelEnum rel = filter.getRel();
        
        if (CollUtil.isEmpty(conditionList)) {
            return "";
        }
        
        String relOperator = (rel == FormDataFilterStruct.RelEnum.OR) ? " OR " : " AND ";
        
        for (int i = 0; i < conditionList.size(); i++) {
            FormDataFilterStruct.Condition condition = conditionList.get(i);
            String conditionSql = buildSingleCondition(condition);
            
            if (StrUtil.isNotBlank(conditionSql)) {
                if (i > 0) {
                    filterBuilder.append(relOperator);
                }
                filterBuilder.append(conditionSql);
            }
        }
        
        if (filterBuilder.length() > 0) {
            return " and (" + filterBuilder.toString() + ")";
        }
        return "";
    }

    /**
     * 构建单个条件 SQL
     */
    private String buildSingleCondition(FormDataFilterStruct.Condition condition) {
        String formItemId = condition.getFormItemId();
        FormDataFilterStruct.QueryMethodEnum method = condition.getMethod();
        Object value = condition.getValue();
        
        if (StrUtil.isBlank(formItemId) || method == null) {
            return "";
        }
        
        if (sqlValidate(formItemId)) {
            return "";
        }
        
        String jsonPath = "JSON_EXTRACT(original_data, '$." + formItemId + "')";
        
        switch (method) {
            case EQ:
                if (value == null) {
                    return jsonPath + " is null";
                }
                return jsonPath + " = " + quoteValue(value);
            
            case NE:
                if (value == null) {
                    return jsonPath + " is not null";
                }
                return jsonPath + " != " + quoteValue(value);
            
            case INCLUDE:
                if (value == null) {
                    return "";
                }
                return "JSON_CONTAINS(" + jsonPath + ", " + quoteValue(value) + ")";
            
            case NOT_INCLUDE:
                if (value == null) {
                    return "";
                }
                return "NOT JSON_CONTAINS(" + jsonPath + ", " + quoteValue(value) + ")";
            
            case IS_NULL:
                return "(" + jsonPath + " is null OR " + jsonPath + " = '' OR " + jsonPath + " = '[]')";
            
            case NOT_NULL:
                return "(" + jsonPath + " is not null AND " + jsonPath + " != '' AND " + jsonPath + " != '[]')";
            
            case GT:
                if (value == null) {
                    return "";
                }
                return jsonPath + " > " + quoteValue(value);
            
            case GE:
                if (value == null) {
                    return "";
                }
                return jsonPath + " >= " + quoteValue(value);
            
            case LT:
                if (value == null) {
                    return "";
                }
                return jsonPath + " < " + quoteValue(value);
            
            case LE:
                if (value == null) {
                    return "";
                }
                return jsonPath + " <= " + quoteValue(value);
            
            case RANGE:
                if (value == null) {
                    return "";
                }
                List<?> rangeValues = convertToList(value);
                if (rangeValues.size() >= 2) {
                    return "(" + jsonPath + " >= " + quoteValue(rangeValues.get(0)) + " AND " + jsonPath + " <= " + quoteValue(rangeValues.get(1)) + ")";
                }
                return "";
            
            case TIME_RANGE:
                Map<String, DateTime> timeRange = getRangDateTime(condition);
                if (timeRange != null && timeRange.containsKey("beginDate") && timeRange.containsKey("endDate")) {
                    DateTime beginDate = timeRange.get("beginDate");
                    DateTime endDate = timeRange.get("endDate");
                    return "(" + jsonPath + " >= '" + beginDate.toString("yyyy-MM-dd HH:mm:ss") + "' AND " + jsonPath + " <= '" + endDate.toString("yyyy-MM-dd HH:mm:ss") + "')";
                }
                return "";
            
            default:
                return "";
        }
    }

    /**
     * 将值转换为列表
     */
    private List<?> convertToList(Object value) {
        if (value instanceof List) {
            return (List<?>) value;
        }
        if (value.getClass().isArray()) {
            return CollUtil.newArrayList((Object[]) value);
        }
        if (value instanceof String) {
            String strValue = (String) value;
            if (strValue.startsWith("[") && strValue.endsWith("]")) {
                try {
                    return JSONUtil.parseArray(strValue);
                } catch (Exception e) {
                    log.warn("Parse range value failed: {}", strValue);
                }
            }
        }
        return CollUtil.newArrayList(value);
    }

    /**
     * 引用值（防止 SQL 注入）
     */
    private String quoteValue(Object value) {
        if (value == null) {
            return "null";
        }
        String strValue = StrUtil.toString(value);
        strValue = strValue.replace("'", "''");
        strValue = strValue.replace("\\", "\\\\");
        return "'" + strValue + "'";
    }

    /**
     * 判断sql是否合法
     *
     * @param str the string
     * @return true 不合法 false 合法
     */
    protected static boolean sqlValidate(String str) {
        String badStr = "(?:')|(?:--)|(/\\*(?:.|[\\n\\r])*?\\*/)|" + "(\\b(select|update|and|or|delete|insert|trancate|char|into|substr|ascii|declare|exec|count|master|into|drop|execute|\\>|\\<)\\b)";
        Pattern compile = Pattern.compile(badStr, Pattern.CASE_INSENSITIVE);
        Matcher matcher = compile.matcher(str);
        return matcher.find();
    }


    @Override
    public List<Map> searchAll(QueryFormResultRequest request) {
        request.validateSqlInjection();
        
        StringBuilder baseSql = new StringBuilder("select * from fm_user_form_data where form_key = '").append(request.getFormKey()).append("'");
        
        StringBuilder whereBuilder = buildWhereConditions(request);
        baseSql.append(whereBuilder);
        baseSql.append(" ORDER BY id DESC");
        
        List<UserFormDataEntity> userFormDataEntities = userFormDataMapper.selectRowsBySql(baseSql.toString());
        return expandData(userFormDataEntities, request.getFilterFields());
    }


    /**
     * 展开数据为一级
     */
    public List<Map> expandData(List<UserFormDataEntity> userFormDataEntities, String[] filterFields) {
        return userFormDataEntities.stream().map(item -> {
            Map<String, Object> processData = item.getOriginalData();
            Map<String, Object> resultMap = BeanUtil.beanToMap(item);
            resultMap.remove(UserFormDataEntity.Fields.originalData);
            resultMap.put(BaseEntity.Fields.createTime, LocalDateTimeUtil.formatNormal(item.getCreateTime()));
            resultMap.put(BaseEntity.Fields.updateTime, LocalDateTimeUtil.formatNormal(item.getUpdateTime()));
            processData.putAll(resultMap);
            if (filterFields != null) {
                Map<String, Object> filterMap = MapUtil.newHashMap();
                for (String filterField : filterFields) {
                    filterMap.put(filterField, processData.get(filterField));
                }
                return filterMap;
            }
            return processData;
        }).collect(Collectors.toList());
    }


}
