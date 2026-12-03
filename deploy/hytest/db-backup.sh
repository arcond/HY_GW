#!/usr/bin/env bash
# hy-gw 9443 일일 백업 (root로 실행: systemd 타이머 hy-gw-db-backup.timer, 수동 sudo 실행 가능)
# - DB: gw-postgres 에서 pg_dump 사용자 지정 형식(-Fc) → pg_restore -l 로 읽히는지 확인한 뒤에만 남긴다
# - 첨부: 결재·게시판 첨부 저장소(gw-backend 의 /var/lib/groupware/board-files)를 tar.gz 로 같이 남긴다 (DB 행만 있고 파일이 없으면 복구가 반쪽이다)
# - 보관: BACKUP_KEEP_DAYS(기본 14)일보다 오래된 이 스크립트의 백업만 지운다 (deploy.sh 의 배포 전 .sql.gz 는 건드리지 않음)
# 복구(예, 서비스 중지 상태 권장):
#   docker exec -i gw-postgres pg_restore -U gw_owner -d groupware --clean --if-exists < groupware-<시각>.dump
#   docker exec -i gw-backend tar -C /var/lib/groupware/board-files -xzf - < files-<시각>.tar.gz
set -euo pipefail

OWNER=${BACKUP_OWNER:-hy0000}
DIR=${BACKUP_DIR:-/home/$OWNER/projects/hy-gw-secrets/backups}
KEEP=${BACKUP_KEEP_DAYS:-14}
ts=$(date -u +%Y%m%d-%H%M%S)
umask 077
mkdir -p "$DIR"

running() { [ -n "$(docker ps -q --filter "name=^$1\$")" ]; }
running gw-postgres || { echo "gw-postgres 가 실행 중이 아닙니다." >&2; exit 1; }

db="$DIR/groupware-$ts.dump"
files="$DIR/files-$ts.tar.gz"
trap 'rm -f "$db.part" "$files.part"' EXIT   # 실패하면 쓰다 만 파일을 남기지 않는다
docker exec gw-postgres pg_dump -U gw_owner -d groupware -Fc > "$db.part"
docker exec -i gw-postgres pg_restore -l < "$db.part" > /dev/null   # 깨진 덤프는 남기지 않는다
mv "$db.part" "$db"
echo "DB 백업: $db ($(du -h "$db" | cut -f1))"

if running gw-backend; then
  docker exec gw-backend tar -C /var/lib/groupware/board-files -czf - . > "$files.part"
  gzip -t "$files.part"
  mv "$files.part" "$files"
  echo "첨부 백업: $files ($(du -h "$files" | cut -f1))"
else
  echo "gw-backend 가 실행 중이 아니라 첨부 백업은 건너뜁니다." >&2
fi

id "$OWNER" >/dev/null 2>&1 && chown "$OWNER:$OWNER" "$DIR"/groupware-"$ts".dump "$DIR"/files-"$ts".tar.gz 2>/dev/null || true
find "$DIR" -maxdepth 1 -type f \( -name 'groupware-*.dump' -o -name 'files-*.tar.gz' \) -mtime +"$KEEP" -print -delete \
  | sed 's/^/오래된 백업 삭제: /'
echo "보관 중: $(find "$DIR" -maxdepth 1 -name 'groupware-*.dump' | wc -l)개 (최근 ${KEEP}일)"
