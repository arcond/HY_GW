import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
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
