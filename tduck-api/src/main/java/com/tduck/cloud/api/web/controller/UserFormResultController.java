package com.tduck.cloud.api.web.controller;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.thread.ThreadUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.core.util.StrUtil;
import com.tduck.cloud.api.util.HttpUtils;
import com.tduck.cloud.common.constant.CommonConstants;
import com.tduck.cloud.common.email.MailService;
import com.tduck.cloud.common.util.Result;
import com.tduck.cloud.common.util.SecurityUtils;
import com.tduck.cloud.common.validator.ValidatorUtils;
import com.tduck.cloud.form.entity.UserFormDataEntity;
import com.tduck.cloud.form.entity.UserFormEntity;
import com.tduck.cloud.form.entity.UserFormViewCountEntity;
import com.tduck.cloud.form.entity.struct.FormSettingSchemaStruct;
import com.tduck.cloud.form.request.ExportRequest;
import com.tduck.cloud.form.request.QueryFormResultRequest;
import com.tduck.cloud.form.service.*;
import com.tduck.cloud.form.util.FormAuthUtils;
import com.tduck.cloud.form.util.FormDataExportUtils;
import com.tduck.cloud.form.util.FormDataImportUtils;
import com.tduck.cloud.wx.mp.service.WxMpUserMsgService;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.annotation.security.PermitAll;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;


/**
 * 表单数据
 *
 * @author : smalljop
 * @description : 表单数据页 当前用户自己使用接口
 * @create : 2020-11-18 18:17
 **/

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/user/form/data")
public class UserFormResultController {
    private final UserFormDataService formResultService;
    private final UserFormSettingService userFormSettingService;
    private final FormDataImportUtils formDataImportUtils;
    private final FormDataExportUtils formDataExportUtils;
    private final UserFormService userFormService;
    private final UserFormViewCountService userFormViewCountService;
    private final WxMpUserMsgService userMsgService;
    private final ConcurrentMap<String, Integer> viewFormMap = new ConcurrentHashMap<>();

    /***
     * 查看表单
     * 记录查看的IP 统计查看用户数
     */
    @GetMapping("view/{formKey}")
    @PermitAll
    public Result<Void> viewForm(HttpServletRequest request, @PathVariable("formKey") String formKey) {
        if (viewFormMap.containsKey(formKey)) {
            userFormViewCountService.increment(formKey);
        } else {
            // 不存在则添加
            Long count = userFormViewCountService.count(formKey);
            if (count == 0) {
                UserFormViewCountEntity entity = new UserFormViewCountEntity();
                entity.setFormKey(formKey);
                entity.setCount(1L);
                userFormViewCountService.save(entity);
            }
            viewFormMap.put(formKey, 1);
        }
        return Result.success();
    }

    /**
     * 查询数据
     *
     * @param request 查询条件
     * @return 数据
     */
    @PostMapping("query")
    public Result queryFormDataTable(@RequestBody QueryFormResultRequest request) {
        FormAuthUtils.hasPermission(request.getFormKey());
        return Result.success(formResultService.listFormDataTable(request));
    }

    /**
     * 获取某条数据详情
     *
     * @param dataId 数据ID
     * @return 数据详情
     */
    @GetMapping("details/{dataId}")
    @PermitAll
    public Result getFormDataDetails(@PathVariable("dataId") String dataId) {
        return formResultService.getFormDataDetails(dataId);
    }


    /**
     * 填写附件导出
     *
     * @param request 请求
     * @return 文件
     */
    @PostMapping("/download/file")
    public Result downloadFormResultFile(@RequestBody QueryFormResultRequest request) {
        return formResultService.downloadFormResultFile(request);
    }


    /**
     * 填写
     *
     * @param entity  填写数据
     * @param request 请求
     * @return
     */
    @PostMapping("/create")
    public Result createFormResult(@RequestBody UserFormDataEntity entity, HttpServletRequest request) {
        ValidatorUtils.validateEntity(entity);
        entity.setSubmitRequestIp(HttpUtils.getIpAddr(request));
        // 如果已经登陆了也记录用户信息 try catch 避免抛出异常
        entity.setCreateBy(SecurityUtils.getUserId() != null ? String.valueOf(SecurityUtils.getUserId()) : null);
        Map<String, Object> result = formResultService.saveFormResult(entity);
        return Result.success(result);
    }


    /**
     * 公开填写
     *
     * @param entity  填写数据
     * @param request 请求
     */
    @PostMapping("/public/create")
    @PermitAll
    public Result<Map<String, Object>> createPublicFormResult(@RequestBody UserFormDataEntity entity, HttpServletRequest request) {
        ValidatorUtils.validateEntity(entity);
        entity.setSubmitRequestIp(HttpUtils.getIpAddr(request));
        Result<Boolean> userFormSettingStatus = userFormSettingService.getUserFormWriteSettingStatus(entity.getFormKey(), entity.getSubmitRequestIp(), entity.getWxOpenId(), CommonConstants.ConstantNumber.ONE);
        if (StrUtil.isNotBlank(userFormSettingStatus.getMsg())) {
            return Result.failed(userFormSettingStatus.getMsg());
        }
        // 如果已经登陆了也记录用户信息 try catch 避免抛出异常
        try {
            entity.setCreateBy(SecurityUtils.getUserId() != null ? String.valueOf(SecurityUtils.getUserId()) : null);
        } catch (Exception ignored) {
        }

        Map<String, Object> result = formResultService.saveFormResult(entity);
        ThreadUtil.execAsync(() -> {
            sendWriteResultNotify(entity);
        });
        return Result.success(result);
    }


    /**
     * 批量删除
     *
     * @param formKey    表单key
     * @param dataIdList 数据ID
     * @return Result
     */
    @PostMapping("/delete/{formKey}")
    public Result deleteFormData(@RequestBody List<String> dataIdList, @PathVariable("formKey") String formKey) {
        formResultService.deleteByIds(dataIdList, formKey);
        return Result.success();
    }


    /**
     * 更新
     *
     * @param entity  填写数据
     * @param request 请求
     * @return Result
     */
    @PostMapping("/update")
    public Result<Void> updateFormResult(@RequestBody UserFormDataEntity entity, HttpServletRequest request) {
        ValidatorUtils.validateEntity(entity);
        try {
            entity.setUpdateBy(String.valueOf(SecurityUtils.getUserId()));
        } catch (Exception ignored) {
        }
        formResultService.updateFormResult(entity);
        return Result.success();
    }

    /**
     * 下载导入模板
     *
     * @param response 响应
     * @param formKey  表单key
     */
    @GetMapping("/import/template")
    public void downloadImportTemplate(HttpServletResponse response, String formKey) {
        formDataImportUtils.importTemplateExcel(response, formKey);
    }

    /**
     * 导出表单数据
     */
    @PostMapping("export")
    public void exportFormData(@RequestBody ExportRequest.FormData exportRequest) {
        formDataExportUtils.exportData(exportRequest);
    }

    /**
     * 导入表单数据
     *
     * @param file 文件
     * @return Result
     */
    @PostMapping("import")
    public Result importFormData(@RequestParam("file") MultipartFile file, UserFormDataEntity dataEntity) throws IOException {
        return Result.success(formDataImportUtils.importFile(file.getInputStream(), dataEntity.getFormKey()));
    }


    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    
    private static final DateTimeFormatter NOTIFY_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @SneakyThrows
    private void sendWriteResultNotify(UserFormDataEntity formDataEntity) {
        String formKey = formDataEntity.getFormKey();
        FormSettingSchemaStruct formSettingSchema = userFormSettingService.getFormSettingSchema(formKey);
        if (ObjectUtil.isNull(formSettingSchema)) {
            return;
        }
        UserFormEntity form = userFormService.getByKey(formKey);
        
        // 构建通知参数
        Map<String, Object> notifyParams = buildNotifyParams(form, formDataEntity);
        
        // 发送邮件通知
        if (StrUtil.isNotBlank(formSettingSchema.getNewWriteNotifyEmail())) {
            MailService.sendTemplateHtmlMail(
                formSettingSchema.getNewWriteNotifyEmail(), 
                "表单【" + form.getTextName() + "】收到新的反馈", 
                "mail/form-write-notify", 
                notifyParams
            );
        }

        // 发送微信通知
        if (StrUtil.isNotBlank(formSettingSchema.getNewWriteNotifyWx())) {
            String wxMsg = buildWxNotifyMessage(form, formDataEntity, notifyParams);
            List<String> openIdList = StrUtil.splitTrim(formSettingSchema.getNewWriteNotifyWx(), ";");
            openIdList.forEach(openId -> {
                userMsgService.sendKfTextMsg("", openId, wxMsg);
            });
        }
    }
    
    /**
     * 构建通知参数
     */
    private Map<String, Object> buildNotifyParams(UserFormEntity form, UserFormDataEntity formDataEntity) {
        Map<String, Object> params = new HashMap<>();
        
        // 表单标题
        params.put("formTitle", form.getTextName());
        params.put("projectName", form.getTextName());
        
        // 提交时间
        LocalDateTime submitTime = formDataEntity.getCreateTime();
        if (submitTime != null) {
            params.put("submitTime", submitTime.format(NOTIFY_DATE_FORMATTER));
        } else {
            params.put("submitTime", DateUtil.now());
        }
        
        // 提交者邮箱：从表单数据中查找邮箱字段
        String submitterEmail = extractEmailFromFormData(formDataEntity);
        params.put("submitterEmail", submitterEmail);
        
        // 提交者：从微信用户信息或创建者获取
        String submitterName = extractSubmitterName(formDataEntity);
        params.put("submitterName", submitterName);
        
        return params;
    }
    
    /**
     * 从表单数据中提取邮箱
     */
    private String extractEmailFromFormData(UserFormDataEntity formDataEntity) {
        Map<String, Object> originalData = formDataEntity.getOriginalData();
        if (originalData == null || originalData.isEmpty()) {
            return null;
        }
        
        // 遍历表单数据，查找邮箱格式的值
        for (Object value : originalData.values()) {
            if (value != null) {
                String strValue = StrUtil.toString(value);
                if (EMAIL_PATTERN.matcher(strValue).matches()) {
                    return strValue;
                }
            }
        }
        
        return null;
    }
    
    /**
     * 提取提交者名称
     */
    private String extractSubmitterName(UserFormDataEntity formDataEntity) {
        // 优先从微信用户信息获取
        Map<String, Object> wxUserInfo = formDataEntity.getWxUserInfo();
        if (wxUserInfo != null && wxUserInfo.containsKey("nickname")) {
            return StrUtil.toString(wxUserInfo.get("nickname"));
        }
        
        // 从创建者ID获取（如果有）
        String createBy = formDataEntity.getCreateBy();
        if (StrUtil.isNotBlank(createBy)) {
            return "用户ID: " + createBy;
        }
        
        return null;
    }
    
    /**
     * 构建微信通知消息
     */
    private String buildWxNotifyMessage(UserFormEntity form, UserFormDataEntity formDataEntity, Map<String, Object> params) {
        StringBuilder sb = new StringBuilder();
        sb.append("📋 您的表单收到新的反馈\n\n");
        sb.append("📝 表单标题：").append(form.getTextName()).append("\n");
        sb.append("⏰ 提交时间：").append(params.get("submitTime")).append("\n");
        
        if (params.get("submitterEmail") != null) {
            sb.append("📧 提交者邮箱：").append(params.get("submitterEmail")).append("\n");
        }
        
        if (params.get("submitterName") != null) {
            sb.append("👤 提交者：").append(params.get("submitterName")).append("\n");
        }
        
        sb.append("\n请登录系统查看完整的表单数据。");
        
        return sb.toString();
    }

}
