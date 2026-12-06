package modi.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisNode;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettucePoolingClientConfiguration;

import io.lettuce.core.ReadFrom;

/**
 * Redis Sentinel 스위치(app.redis.sentinel.enabled)를 고정한다.
 *
 * <ul>
 *   <li>끄면(기본) 지금처럼 spring.data.redis.host 한 대에 붙는다. 로컬 bootRun과 테스트는 이 모드다</li>
 *   <li>켜면 Sentinel에 master를 묻고, Lettuce MasterReplica가 Sentinel을 구독해 +switch-master를 듣자마자 새 master로 옮긴다
 *       (read-from=upstream). 이게 없으면 멈췄다 깨어난 옛 master에 계속 써서 쓰기가 사라진다(랩 실측 정체 120초 → 14초)</li>
 * </ul>
 */
class RedisSentinelConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
			.withUserConfiguration(RedisSentinelConfig.class)
			.withPropertyValues("spring.data.redis.host=redis", "spring.data.redis.port=6379");

	@Test
	@DisplayName("스위치를 끄면 Sentinel 없이 spring.data.redis.host 한 대에 붙는다")
	void off_connects_to_single_redis() {
		runner.run(context -> {
			LettuceConnectionFactory factory = context.getBean(LettuceConnectionFactory.class);
			assertThat(factory.getSentinelConfiguration()).isNull();
			assertThat(factory.getStandaloneConfiguration().getHostName()).isEqualTo("redis");
			assertThat(factory.getClientConfiguration().getReadFrom()).isEmpty();
		});
	}

	@Test
	@DisplayName("스위치를 켜면 Sentinel 3대에 master를 묻고 전환을 따라간다(read-from=upstream)")
	void on_follows_sentinel_master() {
		runner.withPropertyValues("app.redis.sentinel.enabled=true",
				"app.redis.sentinel.master=mymaster",
				"app.redis.sentinel.nodes=sentinel-1:26379,sentinel-2:26379,sentinel-3:26379")
				.run(context -> {
					LettuceConnectionFactory factory = context.getBean(LettuceConnectionFactory.class);
					assertThat(factory.isRedisSentinelAware()).isTrue();
					assertThat(factory.getSentinelConfiguration().getMaster().getName()).isEqualTo("mymaster");
					assertThat(factory.getSentinelConfiguration().getSentinels())
							.extracting(RedisNode::getHost, RedisNode::getPort)
							.containsExactlyInAnyOrder(
									org.assertj.core.groups.Tuple.tuple("sentinel-1", 26379),
									org.assertj.core.groups.Tuple.tuple("sentinel-2", 26379),
									org.assertj.core.groups.Tuple.tuple("sentinel-3", 26379));
					assertThat(factory.getClientConfiguration().getReadFrom()).contains(ReadFrom.UPSTREAM);
				});
	}

	@Test
	@DisplayName("스위치를 켜도 연결 풀 설정은 그대로 산다")
	void on_keeps_connection_pool() {
		runner.withPropertyValues("app.redis.sentinel.enabled=true",
				"app.redis.sentinel.master=mymaster",
				"app.redis.sentinel.nodes=sentinel-1:26379",
				"spring.data.redis.lettuce.pool.enabled=true",
				"spring.data.redis.lettuce.pool.max-active=16")
				.run(context -> {
					LettuceConnectionFactory factory = context.getBean(LettuceConnectionFactory.class);
					assertThat(factory.getClientConfiguration()).isInstanceOf(LettucePoolingClientConfiguration.class);
					assertThat(((LettucePoolingClientConfiguration) factory.getClientConfiguration())
							.getPoolConfig().getMaxTotal()).isEqualTo(16);
					assertThat(factory.getClientConfiguration().getReadFrom()).contains(ReadFrom.UPSTREAM);
				});
	}

	@Test
	@DisplayName("켰는데 master나 Sentinel 주소가 비면 기동이 실패한다")
	void on_without_nodes_fails_fast() {
		runner.withPropertyValues("app.redis.sentinel.enabled=true", "app.redis.sentinel.master=mymaster",
				"app.redis.sentinel.nodes=")
				.run(context -> assertThat(context).hasFailed());
	}
}
