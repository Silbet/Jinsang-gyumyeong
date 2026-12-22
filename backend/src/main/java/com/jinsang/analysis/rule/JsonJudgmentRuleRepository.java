package com.jinsang.analysis.rule;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.jinsang.analysis.Judgment;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * 버전별 JSON 판단 기준 파일을 서버 시작 시 검증하고 메모리에 적재한다.
 */
@Component
public class JsonJudgmentRuleRepository implements JudgmentRuleRepository {
    private static final String DEFAULT_LOCATION_PATTERN = "classpath*:judgment/rules-*.json";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    private final String currentVersion;
    private final Map<String, JudgmentRuleSet> versions;

    @Autowired
    public JsonJudgmentRuleRepository(
            @Value("${jg.analysis.rule-version:v1}") String currentVersion) {
        this(currentVersion, resolveResources(DEFAULT_LOCATION_PATTERN));
    }

    JsonJudgmentRuleRepository(String currentVersion, Resource[] resources) {
        if (currentVersion == null || currentVersion.isBlank()) {
            throw new IllegalStateException("jg.analysis.rule-version must not be blank");
        }
        if (resources == null || resources.length == 0) {
            throw new IllegalStateException("No judgment rule JSON resources found");
        }
        Map<String, JudgmentRuleSet> loaded = new LinkedHashMap<>();
        for (Resource resource : resources) {
            JudgmentRuleSet ruleSet = parseAndValidate(resource);
            if (loaded.put(ruleSet.ruleVersion(), ruleSet) != null) {
                throw new IllegalStateException("Duplicate judgment rule version: " + ruleSet.ruleVersion());
            }
        }
        if (!loaded.containsKey(currentVersion.trim())) {
            throw new IllegalStateException("Configured current rule version not found: " + currentVersion);
        }
        this.currentVersion = currentVersion.trim();
        this.versions = Collections.unmodifiableMap(loaded);
    }

    @Override
    public String currentVersion() {
        return currentVersion;
    }

    @Override
    public Optional<JudgmentRuleSet> findByVersion(String ruleVersion) {
        if (ruleVersion == null || ruleVersion.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(versions.get(ruleVersion.trim()));
    }

    private static Resource[] resolveResources(String locationPattern) {
        try {
            return new PathMatchingResourcePatternResolver().getResources(locationPattern);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to scan judgment rule resources", ex);
        }
    }

    private static JudgmentRuleSet parseAndValidate(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            RawRuleFile raw = JSON.readValue(in, RawRuleFile.class);
            if (raw == null || raw.rules() == null) {
                throw new IllegalStateException("Empty judgment rule file: " + resource.getDescription());
            }
            List<JudgmentRule> rules = raw.rules().stream()
                    .map(r -> {
                        if (r == null) {
                            throw new IllegalArgumentException("Rule entry must not be null");
                        }
                        if (r.evidenceRefs() != null && r.evidenceRefs().stream().anyMatch(ref -> ref == null)) {
                            throw new IllegalArgumentException("evidenceRefs must not contain null for " + r.id());
                        }
                        return new JudgmentRule(
                                r.id(), r.typeId(), r.level(), r.when(), r.except(), r.example(),
                                r.evidenceRefs() == null ? List.of() : List.copyOf(r.evidenceRefs()));
                    })
                    .toList();
            return new JudgmentRuleSet(raw.ruleVersion(), raw.types(), rules);
        } catch (IOException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid judgment rule file " + resource.getDescription() + ": " + ex.getMessage(), ex);
        }
    }

    private record RawRuleFile(
            String ruleVersion,
            Map<String, String> types,
            List<RawRule> rules
    ) {}

    private record RawRule(
            String id,
            String typeId,
            Judgment.Level level,
            String when,
            String except,
            String example,
            List<String> evidenceRefs
    ) {}
}
