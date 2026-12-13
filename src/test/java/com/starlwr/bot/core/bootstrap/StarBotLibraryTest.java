package com.starlwr.bot.core.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * StarBot 依赖信息测试
 */
class StarBotLibraryTest {
    /**
     * 根据 Maven 坐标生成本地路径和仓库地址
     * @param version 依赖版本
     */
    @ParameterizedTest
    @ValueSource(strings = {"1", "1.2.3+build.5", "1.2~rc1"})
    void buildsDependencyPaths(String version) {
        StarBotLibrary library = new StarBotLibrary("com.-Example_tools", ".client-core_2", version);
        String fileName = ".client-core_2-" + version + ".jar";
        String relativePath = "com/-Example_tools/.client-core_2/" + version + "/" + fileName;

        assertThat(library.getFileName()).isEqualTo(fileName);
        assertThat(library.getRelativePath()).isEqualTo(relativePath);
        assertThat(library.getLocalPath(Path.of("lib")))
                .isEqualTo(Path.of("lib", "com", "-Example_tools", ".client-core_2", version, fileName));
        assertThat(URI.create("https://repo.example.com/maven/").resolve(library.getRelativePath()).getRawPath())
                .isEqualTo("/maven/" + relativePath);
    }

    /**
     * 分别报告核心依赖的版本和校验信息错误
     */
    @Test
    void reportsInvalidCoreLibraryInformation() {
        assertThatThrownBy(() -> new StarBotLibrary.Locked("test", "library", "1/2", 1, "0".repeat(64)))
                .hasMessage("无效的 StarBot 核心依赖版本信息：1/2");
        assertThatThrownBy(() -> new StarBotLibrary.Locked("test", "library", "1.0", 1, "invalid"))
                .hasMessage("无效的 StarBot 核心依赖校验信息，请检查启动包完整性");
    }

    /**
     * 拒绝字符不合法或无法用于拼接依赖路径的坐标
     * @param groupId 组名
     * @param artifactId 依赖名称
     * @param version 依赖版本
     * @param field 校验失败的字段名
     */
    @ParameterizedTest
    @CsvSource(textBlock = """
            '',           client,       1.0,   groupId
            .com.example, client,       1.0,   groupId
            com..example, client,       1.0,   groupId
            com.example., client,       1.0,   groupId
            com.ex+ample, client,       1.0,   groupId
            com.ex~ample, client,       1.0,   groupId
            com/example,  client,       1.0,   groupId
            com.example,  '',           1.0,   artifactId
            com.example,  .,            1.0,   artifactId
            com.example,  ..,           1.0,   artifactId
            com.example,  client.,      1.0,   artifactId
            com.example,  client+core,  1.0,   artifactId
            com.example,  client~core,  1.0,   artifactId
            com.example,  ../client,    1.0,   artifactId
            com.example,  client,       '',    version
            com.example,  client,       ..,    version
            com.example,  client,       1.0.,  version
            com.example,  client,       1/2,   version
            """)
    void rejectsInvalidCoordinates(String groupId, String artifactId, String version, String field) {
        assertThatThrownBy(() -> new StarBotLibrary(groupId, artifactId, version))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无效的依赖字段 " + field);
    }
}
