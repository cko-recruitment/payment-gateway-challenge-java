.PHONY: build test verify run e2e docker-build docker-up docker-down docs clean verify-gate security

build:        ## 编译（含契约生成）
	mvn -B clean compile

test:         ## UT + IT（不连 simulator）
	mvn -B test

verify:       ## 完整构建门禁：UT + IT + 覆盖率 + OWASP + 两个 HTML 文档（不连 simulator）
	mvn -B verify

verify-gate:  ## Phase 3 DoD 门禁：mvn verify + JaCoCo 80% + OWASP
	mvn -B clean verify -Pcoverage-gate -Ddependency-check.skip=true

security:  ## OWASP 依赖漏洞扫描（首次需 NVD 数据同步，建议 CI 环境或设置 NVD_API_KEY）
	mvn -B org.owasp:dependency-check-maven:check

run:          ## 本地启动 gateway（需先 make docker-up 起 simulator）
	BANK_URL=http://localhost:8080 mvn -B spring-boot:run

e2e:          ## 起 simulator 后跑 E2E（唯一连接 simulator 的入口）
	docker compose up -d bank_simulator
	mvn -B verify -Pe2e
	docker compose down

docker-build: ## 构建镜像
	docker compose build

docker-up:    ## 起 gateway + simulator
	docker compose up -d

docker-down:  ## 停掉所有服务
	docker compose down

docs:         ## 只生成 design.html 与 api.html
	mvn -B prepare-package

clean:        ## 清理构建产物
	mvn -B clean
