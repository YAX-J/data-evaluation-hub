package com.hub.core.support;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.time.OffsetDateTime;

/**
 * 核心模块测试专用 JSON 编码器；测试类路径不含时间模块，
 * 这里以最小实现补齐 OffsetDateTime 的文本编解码，避免为验证契约引入运行时依赖。
 */
public final class JsonTestSupport {

    /** 禁止实例化该工具类。 */
    private JsonTestSupport() {}

    /**
     * 创建支持 OffsetDateTime 文本往返的对象映射器。
     *
     * @return 可往返 ISO-8601 时间字段的对象映射器。
     */
    public static ObjectMapper mapper() {
        var module = new SimpleModule();
        module.addSerializer(OffsetDateTime.class, new OffsetDateTimeSerializer());
        module.addDeserializer(OffsetDateTime.class, new OffsetDateTimeDeserializer());

        return new ObjectMapper().registerModule(module);
    }

    /** 将时间按 ISO-8601 文本写入，与容器内时间模块的默认文本形式一致。 */
    private static final class OffsetDateTimeSerializer extends JsonSerializer<OffsetDateTime> {

        /** {@inheritDoc} */
        @Override
        public void serialize(
                OffsetDateTime value,
                JsonGenerator generator,
                SerializerProvider serializers)
                throws IOException {
            generator.writeString(value.toString());
        }
    }

    /** 将 ISO-8601 文本恢复为带偏移量的时间。 */
    private static final class OffsetDateTimeDeserializer
            extends JsonDeserializer<OffsetDateTime> {

        /** {@inheritDoc} */
        @Override
        public OffsetDateTime deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            return OffsetDateTime.parse(parser.getValueAsString());
        }
    }
}
