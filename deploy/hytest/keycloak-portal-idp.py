#!/usr/bin/env python3
"""hytest realm 파일에 포털 OIDC IdP("portal")를 넣는다: python3 keycloak-portal-idp.py <포털 주소> < in.json > out.json

- 포털(8443)이 ERP 계정으로 로그인시키고 ID 토큰(preferred_username = ERP 사번)을 준다.
- Keycloak 사용자는 첫 로그인 때 자동으로 만들고(프로필 확인 화면 없음), 매 로그인마다 포털 값으로 덮어쓴다.
- 포털 roles 클레임의 SYSTEM_ADMIN 은 realm 역할 SYSTEM_ADMIN 으로 (없어지면 회수, FORCE).
- 클라이언트 비밀값은 ${PORTAL_OIDC_CLIENT_SECRET} 자리표시자로 두고 Keycloak이 가져올 때 환경 변수로 채운다.
- 데모 비밀번호 계정(admin.kr 등)은 넣지 않는다: hytest 로그인은 포털 ERP 계정뿐 (CI realm 에는 그대로 있다).
"""
import json
import sys

portal = sys.argv[1].rstrip("/")
realm = json.load(sys.stdin)
realm["identityProviders"] = [{
    "alias": "portal",
    "displayName": "HY 포털 (ERP 계정)",
    "providerId": "oidc",
    "enabled": True,
    "trustEmail": True,
    "storeToken": False,
    "firstBrokerLoginFlowAlias": "first broker login",
    "config": {
        "issuer": portal,
        "authorizationUrl": f"{portal}/oidc/authorize",
        "tokenUrl": f"{portal}/oidc/token",
        "jwksUrl": f"{portal}/oidc/jwks",
        "useJwksUrl": "true",
        "validateSignature": "true",
        "clientId": "hy-groupware",
        "clientSecret": "${PORTAL_OIDC_CLIENT_SECRET}",
        "clientAuthMethod": "client_secret_post",
        "defaultScope": "openid",
        "disableUserInfo": "true",
        "syncMode": "FORCE",
    },
}]
realm["identityProviderMappers"] = [{
    "name": "portal-system-admin",
    "identityProviderAlias": "portal",
    "identityProviderMapper": "oidc-role-idp-mapper",
    "config": {"syncMode": "FORCE", "claim": "roles", "claim.value": "SYSTEM_ADMIN", "role": "SYSTEM_ADMIN"},
}]
realm["users"] = []  # Keycloak 비밀번호 로그인 막기: 로컬 계정 0개 (포털에서 온 사용자는 첫 로그인 때 자동 생성)
json.dump(realm, sys.stdout, ensure_ascii=False, indent=2)
