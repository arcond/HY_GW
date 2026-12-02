import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      // 모든 프론트엔드 API 요청은 1계층 Gateway -> 2계층 BFF로만 전달
      "/bff": { target: "http://localhost:8080", changeOrigin: true }
    }
  }
});
