package com.hub.controlplane.service.dataset;

import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 已授权调用方使用的有界私有分片读取器；不对外暴露 HTTP 或对象路径。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class DatasetSampleReader {

    /** 当前服务的目录。 */
    private final DatasetMapper datasets;

    /** 版本固定的对象读取。 */
    private final DatasetObjectStore store;

    /** 有界分片解析。 */
    private final DatasetFiles files;

    /**
     * 在上层权限或任务租约检查后读取一页真实样本。
     *
     * @param project 源项目。
     * @param version 固定版本。
     * @param offset 起始位置。
     * @param size 有界页大小。
     * @return 真实样本，按目录排序。
     */
    public List<DatasetSampleVO> read(
            String project,
            String version,
            long offset,
            int size) {
        var locations = DatasetConverter.samples(datasets.samples(project, version, size, offset));
        var values = new ArrayList<DatasetSampleVO>();
        for (var index :
                locations.stream().map(sample -> sample.getShardIndex()).distinct().toList()) {
            var shard =
                    DatasetConverter.shards(datasets.shards(project, version)).stream()
                            .filter(value -> value.getIndex() == index)
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new HubException(
                                                    ErrorCode.SERVICE_UNAVAILABLE, "样本分片定位缺失"));
            Path path = null;

            try {
                path = Files.createTempFile("hub-preview-", ".parquet");
                store.download(
                        shard.getObjectKey(), shard.getObjectVersionId(), path, 128L * 1024 * 1024);
                values.addAll(
                        files.preview(
                                path,
                                locations.stream()
                                        .filter(sample -> sample.getShardIndex() == index)
                                        .map(sample -> sample.getRowIndex())
                                        .toList()));
            } catch (IOException exception) {
                throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "样本预览暂不可用");
            } finally {
                if (path != null) {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException exception) {
                        // 临时文件使用随机名称，不把内容或路径写入日志。
                    }
                }
            }
        }
        var positions = new HashMap<String, Long>();
        locations.forEach(location -> positions.put(location.getSampleId(), location.getOrdinal()));
        values.sort(Comparator.comparingLong(value -> positions.get(value.getId())));

        return values;
    }
}
