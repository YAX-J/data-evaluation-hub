package com.hub.core.spi.sut;

import com.hub.core.dto.sut.SutConfig;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 与厂商无关的被测对象适配接口，声明插件类型、预测调用和规范化配置哈希。
 */
public interface SutAdapter {

    /**
     * 声明被测对象适配器的类型标识。
     *
     * @return 非空白且可用于插件选择的类型标识。
     */
    @NotBlank
    String type();

    /**
     * 调用被测对象并返回预测及观测数据；凭证解析和实际调用由实现负责。
     *
     * @param sample 当前输入或待验证的样本。
     * @param config 绑定项目与服务版本的被测对象配置。
     * @return 与样本和被测版本关联的预测结果。
     */
    @NotNull
    @Valid
    PredictionResult predict(@NotNull @Valid DataSample sample, @NotNull @Valid SutConfig config);

    /**
     * 声明调用配置的确定性 SHA-256 哈希计算入口，算法由适配器实现。
     *
     * @param config 绑定项目与服务版本的被测对象配置。
     * @return 长度为 64 的小写十六进制配置指纹。
     */
    @NotBlank
    @Pattern(regexp = "[0-9a-f]{64}")
    String canonicalConfigHash(@NotNull @Valid SutConfig config);
}
