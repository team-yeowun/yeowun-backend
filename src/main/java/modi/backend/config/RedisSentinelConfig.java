package modi.backend.config;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import io.lettuce.core.ReadFrom;
import lombok.extern.slf4j.Slf4j;

/**
 * Redis Sentinel 연결(스위치 app.redis.sentinel.enabled, 운영 compose 기본 켬).
 *
 * <ul>
 *   <li>꺼져 있으면 이 설정 전체가 미등록이라 부트 자동구성이 spring.data.redis.host 한 대에 붙는다(로컬 bootRun, 테스트,
 *       비상 복귀). spring.data.redis.sentinel.*를 쓰지 않는 이유: 환경 변수로 빈 값을 넘기면 "속성 있음"으로 묶여 노드 0개짜리
 *       Sentinel 설정이 잡혀 기동이 깨진다(복제본 DataSource, cluster.nodes와 같은 함정)</li>
 *   <li>켜지면 연결 정보를 Sentinel 모드로 바꿔 Lettuce가 Sentinel에 master를 묻는다</li>
 *   <li>read-from=upstream: Lettuce MasterReplica가 Sentinel을 구독해 +switch-master를 듣자마자 새 master로 옮긴다. 없으면 공유
 *       연결이 연결할 때만 master를 물어서, 멈췄다 깨어난 옛 master에 강등 전 약 10초 동안 계속 쓰고 그 쓰기는 사라진다
 *       (랩 1000건, master 30초 멈춤 기준 정체 120초 → 14초, 재지시 16 → 0)</li>
 * </ul>
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.redis.sentinel", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(RedisSentinelProperties.class)
public class RedisSentinelConfig {

	@Bean
	DataRedisConnectionDetails redisSentinelConnectionDetails(RedisSentinelProperties sentinel, DataRedisProperties redis) {
		if (!StringUtils.hasText(sentinel.master()) || sentinel.nodes().isEmpty()) {
			throw new IllegalStateException("app.redis.sentinel.enabled=true인데 master나 nodes가 비었다: " + sentinel);
		}
		List<DataRedisConnectionDetails.Node> nodes = sentinel.nodes().stream().map(RedisSentinelConfig::node).toList();
		log.info("Redis Sentinel 모드: master={}, sentinels={}", sentinel.master(), sentinel.nodes());
		return new SentinelConnectionDetails(sentinel.master(), nodes, redis.getDatabase(),
				blankToNull(redis.getUsername()), blankToNull(redis.getPassword()));
	}

	@Bean
	LettuceClientConfigurationBuilderCustomizer redisSentinelReadFromUpstream() {
		return builder -> builder.readFrom(ReadFrom.UPSTREAM);
	}

	private static DataRedisConnectionDetails.Node node(String hostAndPort) {
		int colon = hostAndPort.lastIndexOf(':');
		if (colon <= 0 || colon == hostAndPort.length() - 1) {
			throw new IllegalStateException("Sentinel 주소는 host:port 꼴이다: " + hostAndPort);
		}
		return new DataRedisConnectionDetails.Node(hostAndPort.substring(0, colon),
				Integer.parseInt(hostAndPort.substring(colon + 1)));
	}

	private static String blankToNull(String value) {
		return StringUtils.hasText(value) ? value : null;
	}

	/** 데이터 노드 계정은 spring.data.redis의 값을 그대로 쓰고, Sentinel 자체에는 인증이 없다. */
	private record SentinelConnectionDetails(String master, List<Node> nodes, int database, String username,
			String password) implements DataRedisConnectionDetails {

		@Override
		public String getUsername() {
			return username;
		}

		@Override
		public String getPassword() {
			return password;
		}

		@Override
		public Sentinel getSentinel() {
			return new Sentinel() {
				@Override
				public int getDatabase() {
					return database;
				}

				@Override
				public String getMaster() {
					return master;
				}

				@Override
				public List<Node> getNodes() {
					return nodes;
				}

				@Override
				public String getUsername() {
					return null;
				}

				@Override
				public String getPassword() {
					return null;
				}
			};
		}
	}
}
