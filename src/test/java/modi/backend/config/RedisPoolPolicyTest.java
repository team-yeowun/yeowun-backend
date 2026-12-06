package modi.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Lettuce 연결 풀 크기를 소비 루프 수에 묶는다.
 *
 * <p>블로킹 XREADGROUP은 읽는 동안 전용 연결을 붙잡는다. 풀의 max-active가 동시에 블로킹으로 읽는 루프 수보다 작으면
 * 남는 루프가 연결을 기다리며 줄을 서서 그 큐의 소비가 늦어진다. 워커 수나 결과 컨슈머 수를 늘리면 이 테스트가 풀도 늘리라고 알린다.
 */
class RedisPoolPolicyTest {

	@Test
	@DisplayName("Lettuce 풀은 켜져 있고 max-active가 블로킹 소비 루프 수(단계 워커 + 결과 + DLQ 보관) 이상이다")
	@SuppressWarnings("unchecked")
	void pool_covers_every_blocking_consumer_loop() throws IOException {
		Map<String, Object> yaml = firstDocument();
		Map<String, Object> pool = path(yaml, "spring", "data", "redis", "lettuce", "pool");
		assertThat(pool.get("enabled")).as("commons-pool2가 있으면 부트가 저절로 켜므로 값을 드러내 둔다").isEqualTo(true);

		Map<String, Object> ingestion = path(yaml, "app", "ingestion");
		Map<String, Object> steps = (Map<String, Object>) ingestion.get("steps");
		int workers = steps.values().stream()
				.mapToInt(step -> ((Number) ((Map<String, Object>) step).get("workers")).intValue())
				.sum();
		int results = ((Number) path(ingestion, "consumers").get("results")).intValue();
		int deadLetterKeeper = 1;

		int blockingLoops = workers + results + deadLetterKeeper;
		assertThat(((Number) pool.get("max-active")).intValue())
				.as("블로킹 소비 루프 %d개(워커 %d + 결과 %d + DLQ 보관 %d)", blockingLoops, workers, results, deadLetterKeeper)
				.isGreaterThanOrEqualTo(blockingLoops);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> firstDocument() throws IOException {
		try (InputStream in = RedisPoolPolicyTest.class.getResourceAsStream("/application.yaml")) {
			assertThat(in).as("application.yaml을 찾지 못했다").isNotNull();
			return (Map<String, Object>) new Yaml().loadAll(in).iterator().next();
		}
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> path(Map<String, Object> root, String... keys) {
		Map<String, Object> node = root;
		for (String key : keys) {
			node = (Map<String, Object>) node.get(key);
			assertThat(node).as("application.yaml에 %s가 없다", key).isNotNull();
		}
		return node;
	}
}
