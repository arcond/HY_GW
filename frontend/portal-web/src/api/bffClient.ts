/**
 * [2계층 Portal BFF 전용 클라이언트]
 * 브라우저에 토큰을 저장하지 않고 HttpOnly 세션 쿠키 + X-Active-Company 헤더만 전송합니다.
 */
/** 앱이 놓인 경로: 개발 "/" , 8443 포털 아래 "/gw/" (vite.config.ts base) */
export const BASE = import.meta.env.BASE_URL;
export const LOGIN_URL = `${BASE}oauth2/authorization/keycloak`;

export async function bffFetch<T>(
  path: string,
  activeCompany: string,
  options: RequestInit = {}
): Promise<T> {
  const res = await fetch(`${BASE}bff${path}`, {
    ...options,
    credentials: "include",
    headers: {
      "Content-Type": "application/json",
      "X-Active-Company": activeCompany,
      ...(options.headers || {}),
    },
  });
  if (res.status === 401) {
    window.location.href = LOGIN_URL;
    throw new Error("인증이 필요합니다.");
  }
  if (!res.ok) throw new Error(`API 오류 (${res.status}): ${await res.text()}`);
  return res.json() as Promise<T>;
}
