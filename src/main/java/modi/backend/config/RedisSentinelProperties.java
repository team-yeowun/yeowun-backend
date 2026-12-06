package modi.backend.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Redis Sentinel 스위치와 주소(app.redis.sentinel).
 *
 * @param enabled 켜면 Sentinel에 master를 묻고 전환을 따라간다. 끄면 spring.data.redis.host 한 대(로컬, 테스트, 비상 복귀)
 * @param master Sentinel이 감시하는 master 이름(sentinel monitor의 이름)
 * @param nodes Sentinel 주소 목록(host:port)
 */
@ConfigurationProperties(prefix = "app.redis.sentinel")
public record RedisSentinelProperties(boolean enabled, String master, List<String> nodes) {

	public RedisSentinelProperties {
		nodes = nodes == null ? List.of() : nodes.stream().map(String::trim).filter(node -> !node.isEmpty()).toList();
	}
}
