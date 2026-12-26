# Auctora - project-level task runner.
# Requires GNU Make, Java 21 + Maven, Node 22 + npm, and Docker Compose (for DB/E2E/prod).
# Works with both POSIX sh (Linux/macOS/Git Bash/WSL) and Windows cmd.exe.
#
# Common workflows:
#   make dev                 # local PostgreSQL + Spring Boot dev server on :8080
#   make test                # fast checks: 66 JUnit tests + SDKs + frontend lint/build
#   make test-e2e            # full-stack Playwright + Docker Compose suite on :18080
#   make build               # self-contained jar (API + bundled SPA)
#   make prod-up             # production compose stack after exporting AUCTORA_* secrets

COMPOSE     ?= docker compose
MVN         ?= mvn
NPM         ?= npm
E2E_PORT    ?= 18080
DEV_DB_PORT ?= 5432
PORT        ?= 8080

ifeq ($(OS),Windows_NT)
ENV_E2E = set AUCTORA_E2E_PORT=$(E2E_PORT)&&
ENV_DEV_DB = set AUCTORA_DEV_DB_PORT=$(DEV_DB_PORT)&&
ENV_PROD = set PORT=$(PORT)&&
else
ENV_E2E = AUCTORA_E2E_PORT=$(E2E_PORT)
ENV_DEV_DB = AUCTORA_DEV_DB_PORT=$(DEV_DB_PORT)
ENV_PROD = PORT=$(PORT)
endif

.DEFAULT_GOAL := help

.PHONY: help install dev dev-db-up dev-db-down dev-db-reset \
        test test-backend test-frontend test-sdk test-python-sdk test-e2e test-e2e-api test-e2e-ui \
        e2e-stack-up e2e-stack-down build docker-build prod-up prod-down clean supply-chain ci

help:
	@echo Auctora targets
	@echo Setup and local development
	@echo   install         Install frontend and E2E npm dependencies + Chromium
	@echo   dev-db-up       Start local PostgreSQL 16 for the dev profile (localhost:5432)
	@echo   dev-db-down     Stop the local dev database
	@echo   dev-db-reset    Stop the local dev database and delete its data volume
	@echo   dev             Run the Spring Boot dev profile against local PostgreSQL (:8080)
	@echo Tests
	@echo   test            Fast checks: JUnit ITs (H2) + frontend lint/build, no Docker
	@echo   test-backend    Backend integration tests (66 JUnit 5 + MockMvc tests)
	@echo   test-frontend   Frontend lint, type-check and production build
	@echo   test-sdk        TypeScript SDK build + local HTTP tests
	@echo   test-python-sdk Python SDK + CLI unit tests
	@echo   test-e2e        Full-stack Playwright + Docker Compose suite (prod, Postgres, browser)
	@echo   test-e2e-api    E2E API/deployment specs only
	@echo   test-e2e-ui     E2E browser UI spec only
	@echo   e2e-stack-up    Start the isolated prod E2E stack for manual inspection (:18080)
	@echo   e2e-stack-down  Tear down the isolated E2E stack and its database volume
	@echo Build and deployment
	@echo   build           Build the self-contained jar with the bundled dashboard
	@echo   docker-build    Build the single production Docker image
	@echo   prod-up         Start prod Compose stack (needs AUCTORA_* secrets)
	@echo   prod-down       Stop the prod Compose stack
	@echo   clean           Remove build output and test reports
	@echo   supply-chain    Generate CycloneDX SBOM (and test SDK)
	@echo   ci              install + test + test-e2e + supply-chain + docker-build

install: ## Install frontend and E2E npm dependencies + Chromium
	cd frontend && $(NPM) ci --no-audit --no-fund
	cd e2e && $(NPM) ci --no-audit --no-fund
	cd e2e && npx playwright install chromium

dev-db-up: ## Start local PostgreSQL 16 for the dev profile
	$(ENV_DEV_DB) $(COMPOSE) -f docker-compose.dev.yml up -d --wait

dev-db-down: ## Stop the local dev database
	$(COMPOSE) -f docker-compose.dev.yml down

dev-db-reset: ## Stop the local dev database and delete its data volume
	$(COMPOSE) -f docker-compose.dev.yml down -v

dev: dev-db-up ## Run the Spring Boot dev profile against local PostgreSQL (:8080)
	cd backend && $(MVN) -q -B spring-boot:run

test: test-backend test-sdk test-python-sdk test-frontend ## Fast checks: JUnit + SDKs + frontend, no Docker

test-backend: ## Backend integration tests (H2 test-scoped)
	cd backend && $(MVN) -B test

test-frontend: ## Frontend lint, type-check and production build
	cd frontend && $(NPM) run lint && $(NPM) run build

test-sdk: ## TypeScript SDK build + local HTTP tests
	cd sdks/typescript && $(NPM) ci --no-audit --no-fund && $(NPM) test

test-python-sdk: ## Python SDK + CLI unit tests
	cd sdks/python && python -m unittest discover -s tests

test-e2e: ## Full-stack Playwright + Docker Compose suite
	cd e2e && $(ENV_E2E) $(NPM) test

test-e2e-api: ## E2E API/deployment specs only
	cd e2e && $(ENV_E2E) $(NPM) run test:api

test-e2e-ui: ## E2E browser UI spec only
	cd e2e && $(ENV_E2E) $(NPM) run test:ui

e2e-stack-up: ## Start the isolated prod E2E stack for manual inspection
	cd e2e && $(ENV_E2E) $(NPM) run stack:up

e2e-stack-down: ## Tear down the isolated E2E stack and its database volume
	cd e2e && $(ENV_E2E) $(NPM) run stack:down

build: test-sdk test-frontend ## Build the self-contained jar with the bundled dashboard
	cd backend && $(MVN) -B package

docker-build: ## Build the single production Docker image
	$(COMPOSE) -f docker-compose.yml build

prod-up: ## Start prod Compose stack (needs AUCTORA_JWT_SECRET, AUCTORA_MASTER_KEY, AUCTORA_DB_PASSWORD)
	@echo Starting Auctora prod stack on port $(PORT)...
	$(ENV_PROD) $(COMPOSE) -f docker-compose.yml up -d --build --wait

prod-down: ## Stop the prod Compose stack
	$(COMPOSE) -f docker-compose.yml down

clean: ## Remove build output and test reports
ifeq ($(OS),Windows_NT)
	-if exist backend\target rmdir /s /q backend\target
	-if exist frontend\dist rmdir /s /q frontend\dist
	-if exist e2e\test-results rmdir /s /q e2e\test-results
	-if exist e2e\playwright-report rmdir /s /q e2e\playwright-report
else
	rm -rf backend/target frontend/dist e2e/test-results e2e/playwright-report
endif

ci: install test test-e2e supply-chain docker-build ## Run everything CI runs

supply-chain: test-sdk ## Generate SBOM and verify SDK (see .github/workflows/ci.yml)
	cd backend && $(MVN) -B -q cyclonedx:makeBom@generate-sbom
