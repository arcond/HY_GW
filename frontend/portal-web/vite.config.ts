import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  // 8443 포털 아래(/gw/)로 빌드할 때만 GW_BASE_PATH=/gw/ (Dockerfile.frontend 빌드 인자)
  base: process.env.GW_BASE_PATH || "/",
  server: {
    port: 5173,
    proxy: {
      // 모든 프론트엔드 API 요청은 BFF로만 전달. Host를 유지해야 OIDC redirect_uri 검증이 일치한다.
      "/bff": { target: "http://localhost:8080", changeOrigin: false },
      // Keycloak OIDC 로그인 시작/콜백도 같은 오리진(5173)으로 프록시해 세션 쿠키를 공유한다.
      "/oauth2": { target: "http://localhost:8080", changeOrigin: false },
      "/login/oauth2": { target: "http://localhost:8080", changeOrigin: false }
    }
  }
});
