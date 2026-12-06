package modi.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * 운영 compose의 인프라 정책(자동 재시작, 데이터 저장소 포트 노출 범위)을 고정한다.
 *
 * <ul>
 *   <li>재시작 정책이 없으면 컨테이너가 죽거나 EC2가 재부팅됐을 때 다음 배포 전까지 다시 뜨지 않는다.
 *       nginx만 살아 있고 뒤의 앱, DB, Redis가 비어 수집과 서비스가 함께 멈춘다</li>
 *   <li>레포가 공개라 compose의 DB 비밀번호가 드러나 있고 Redis는 비밀번호가 없다. 보안 그룹 하나에만 기대지 않도록
 *       MySQL과 Redis는 호스트 루프백에만 연다(같은 compose 네트워크의 앱은 서비스 이름으로 붙고,
 *       호스트에서는 SSH 터널로 127.0.0.1에 붙는다)</li>
 *   <li>Redis Sentinel(master 1 + replica 2 + Sentinel 3): replica와 Sentinel은 호스트 포트를 열지 않는다. Sentinel이 failover로
 *       바꾼 역할이 재시작과 재생성 뒤에도 남도록 역할을 명령줄({@code --replicaof})에 박지 않고 볼륨의 설정 파일에 둔다.
 *       명령줄에 박으면 failover 뒤 재부팅이나 배포 때 옛 master가 다시 master로 떠 Sentinel의 구성과 어긋난다</li>
 * </ul>
 */
class ComposeInfraPolicyTest {

	/** 죽으면 서비스나 수집이 멈추는 컨테이너. */
	private static final List<String> MUST_RESTART = List.of("mysql", "mysql-replica", "redis", "redis-replica-1",
			"redis-replica-2", "sentinel-1", "sentinel-2", "sentinel-3", "app-1", "app-2");

	private static final List<String> REDIS_NODES = List.of("redis", "redis-replica-1", "redis-replica-2");

	private static final List<String> SENTINELS = List.of("sentinel-1", "sentinel-2", "sentinel-3");

	/** 밖으로 열리면 안 되는 데이터 저장소. */
	private static final List<String> LOOPBACK_ONLY = List.of("mysql", "redis");

	@Test
	@DisplayName("앱, DB, Redis 컨테이너는 죽거나 서버가 재부팅되면 스스로 다시 뜬다")
	void core_services_restart_unless_stopped() {
		for (String name : MUST_RESTART) {
			assertThat(service(name).get("restart"))
					.as("compose.yaml %s 서비스에 restart: unless-stopped가 없으면 죽은 뒤 다음 배포까지 비어 있다", name)
					.isEqualTo("unless-stopped");
		}
	}

	@Test
	@DisplayName("MySQL과 Redis의 호스트 포트는 루프백에만 열린다")
	@SuppressWarnings("unchecked")
	void data_stores_publish_only_on_loopback() {
		for (String name : LOOPBACK_ONLY) {
			List<String> ports = (List<String>) service(name).getOrDefault("ports", List.of());
			assertThat(ports)
					.as("compose.yaml %s 포트가 0.0.0.0에 열리면 보안 그룹 하나만 남는다", name)
					.allSatisfy(port -> assertThat(port).startsWith("127.0.0.1:"));
		}
	}

	@Test
	@DisplayName("Redis replica와 Sentinel은 호스트 포트를 열지 않는다")
	void replicas_and_sentinels_publish_no_host_port() {
		Stream.of("redis-replica-1", "redis-replica-2", "sentinel-1", "sentinel-2", "sentinel-3")
				.forEach(name -> assertThat(service(name).get("ports"))
						.as("compose.yaml %s는 같은 네트워크의 앱과 Sentinel만 붙으면 된다", name)
						.isNull());
	}

	@Test
	@DisplayName("Redis 노드와 Sentinel은 볼륨의 설정 파일로 떠서 failover로 바뀐 역할이 재시작 뒤에도 남는다")
	@SuppressWarnings("unchecked")
	void roles_live_in_config_files_on_volumes() {
		for (String name : REDIS_NODES) {
			String command = command(name);
			assertThat(command).as("%s는 /data/redis.conf로 떠야 Sentinel의 CONFIG REWRITE가 역할을 남긴다", name)
					.contains("redis-server /data/redis.conf");
			assertThat(command).as("%s 명령줄에 역할을 박으면 재시작마다 그 역할로 돌아간다", name)
					.doesNotContain("--replicaof").doesNotContain("--slaveof");
			assertThat((List<String>) service(name).get("volumes")).anySatisfy(volume -> assertThat(volume).endsWith(":/data"));
		}
		for (String name : SENTINELS) {
			assertThat(command(name)).contains("redis-server /data/sentinel.conf --sentinel");
			assertThat((List<String>) service(name).get("volumes")).anySatisfy(volume -> assertThat(volume).endsWith(":/data"));
		}
	}

	@Test
	@DisplayName("Redis 노드의 헬스체크와 기동 순서는 역할과 무관하다(failover 뒤 전체 재생성에도 교착이 없다)")
	@SuppressWarnings("unchecked")
	void redis_health_and_order_ignore_role() {
		for (String name : REDIS_NODES) {
			Map<String, Object> healthcheck = (Map<String, Object>) service(name).get("healthcheck");
			assertThat(String.join(" ", (List<String>) healthcheck.get("test")))
					.as("%s의 healthy를 \"replica면 master와 붙었을 때\"로 두면 failover 뒤 replica가 된 redis가 아직 안 뜬 새 master를"
							+ " 기다리며 unhealthy로 남고, redis를 기다리는 나머지가 못 떠 교착된다", name)
					.doesNotContain("master_link_status").doesNotContain("role:");
		}
		for (String name : List.of("redis-replica-1", "redis-replica-2")) {
			assertThat(service(name).get("depends_on"))
					.as("%s는 redis를 기다리지 않는다(failover 뒤에는 자기가 master일 수 있다)", name)
					.isNull();
		}
	}

	@Test
	@DisplayName("Sentinel은 quorum 2, 다운 판정 5초, failover-timeout 30초로 master를 감시한다")
	void sentinels_watch_master_with_lab_tested_timings() {
		for (String name : SENTINELS) {
			assertThat(command(name))
					.contains("sentinel monitor mymaster redis 6379 2")
					.contains("sentinel down-after-milliseconds mymaster 5000")
					.as("재시도 간격은 failover-timeout의 2배라 기본 180초면 투표가 갈린 뒤 6분을 기다린다")
					.contains("sentinel failover-timeout mymaster 30000");
		}
	}

	@Test
	@DisplayName("운영 Redis 노드는 replica가 하나도 붙어 있지 않으면 쓰기를 거절한다(min-replicas-to-write 1)")
	void master_rejects_writes_without_replica_in_production() throws java.io.IOException {
		for (String name : REDIS_NODES) {
			assertThat(command(name))
					.contains("--min-replicas-to-write ${REDIS_MIN_REPLICAS_TO_WRITE:-0}")
					.contains("--min-replicas-max-lag 10");
		}
		assertThat(Files.readString(Path.of(".github/workflows/deploy.yml")))
				.as("로컬 bootRun은 replica 없이 redis 하나라 기본 0, 운영만 deploy.yml이 1을 쓴다")
				.contains("REDIS_MIN_REPLICAS_TO_WRITE=1");
	}

	@Test
	@DisplayName("운영 앱은 Sentinel 모드로 뜬다(REDIS_SENTINEL_ENABLED 기본 true)")
	@SuppressWarnings("unchecked")
	void apps_use_sentinel_by_default() {
		for (String name : List.of("app-1", "app-2")) {
			assertThat((List<String>) service(name).get("environment"))
					.contains("REDIS_SENTINEL_ENABLED=${REDIS_SENTINEL_ENABLED:-true}");
		}
	}

	@SuppressWarnings("unchecked")
	private static String command(String name) {
		Object command = service(name).get("command");
		assertThat(command).as("compose.yaml %s에 command가 없다", name).isNotNull();
		return command instanceof List<?> parts ? String.join(" ", (List<String>) parts) : command.toString();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> service(String name) {
		Path compose = Path.of("compose.yaml");
		assertThat(compose).as("프로젝트 루트에서 compose.yaml을 찾지 못했다").exists();
		try {
			Map<String, Object> root = new Yaml().load(Files.readString(compose));
			Map<String, Object> services = (Map<String, Object>) root.get("services");
			Map<String, Object> service = (Map<String, Object>) services.get(name);
			assertThat(service).as("compose.yaml에 %s 서비스가 없다", name).isNotNull();
			return service;
		} catch (java.io.IOException e) {
			throw new IllegalStateException("compose.yaml을 읽지 못했다", e);
		}
	}
}
