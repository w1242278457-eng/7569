package com.tduck.cloud.form.entity.enums;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonValue;
import com.tduck.cloud.common.entity.IDictEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@AllArgsConstructor
@NoArgsConstructor
public enum FormDataSubmitStatusEnum implements IDictEnum<String> {

    ALL("all", "全部"),
    COMPLETED("completed", "已完成"),
    INCOMPLETE("incomplete", "未完成"),
    HAS_WECHAT("has_wechat", "有微信信息"),
    NO_WECHAT("no_wechat", "无微信信息"),
    HAS_SUBMITTER("has_submitter", "有提交者"),
    NO_SUBMITTER("no_submitter", "无提交者");

    @EnumValue
    @JsonValue
    private String value;

    private String desc;

}
