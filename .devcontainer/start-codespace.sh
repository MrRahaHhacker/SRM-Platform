#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

echo "==> 1. Checking backend/.env..."
if [ ! -f backend/.env ]; then
  cp backend/.env.example backend/.env
  RAND_DB_PASS="$(openssl rand -hex 18)"
  RAND_JWT="$(openssl rand -base64 48 | tr -d '\n')"
  sed -i "s|^DB_PASSWORD=.*|DB_PASSWORD=${RAND_DB_PASS}|" backend/.env
  sed -i "s|^SRM_JWT_SECRET=.*|SRM_JWT_SECRET=${RAND_JWT}|" backend/.env
  sed -i "s|^SRM_CORS_ALLOWED_ORIGINS=.*|SRM_CORS_ALLOWED_ORIGINS=http://localhost:3000,https://*.app.github.dev|" backend/.env
  echo "    Created backend/.env with freshly generated random DB_PASSWORD and SRM_JWT_SECRET."
fi

echo "==> 2. Starting PostgreSQL 16 via Docker Compose..."
(cd backend && docker compose up -d postgres)

echo "==> 3. Waiting for PostgreSQL health..."
for i in $(seq 1 20); do
  if (cd backend && docker compose exec -T postgres pg_isready -U srm_app -d srm_erp >/dev/null 2>&1); then
    echo "    PostgreSQL is ready!"
    break
  fi
  sleep 2
done

echo ""
echo "Ready! Open two terminals in Codespaces:"
echo ""
echo "  Terminal 1 (Java Spring Boot Backend on :8080):"
echo "    cd backend && set -a && source .env && set +a && mvn spring-boot:run -Dspring-boot.run.profiles=dev"
echo ""
echo "  Terminal 2 (Angular Frontend on :3000 proxying /api/v1 -> :8080):"
echo "    npx ng serve --port=3000 --host=0.0.0.0 --proxy-config proxy.conf.json"
echo ""
echo "  First-time Super Admin bootstrap (run once):"
echo "    curl -X POST http://localhost:8080/api/v1/auth/bootstrap-admin \\"
echo "      -H 'Content-Type: application/json' \\"
echo "      -d '{\"email\":\"admin@company.com\",\"password\":\"YourStrongPass!2026\",\"fullName\":\"Platform Super Admin\"}'"
echo ""
