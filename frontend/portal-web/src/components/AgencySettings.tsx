import React, { useCallback, useEffect, useState } from "react";
import { ApprovalAgency, OrgTree, SecurityLevel, useGroupware } from "../context/GroupwareContext";
import { memberLabel } from "./ApprovalLineDialog";

/**
 * [부재·대결 설정] 내가 자리를 비우는 동안 같은 법인 재직자에게 결재를 맡긴다.
 * 위임자는 서버가 로그인 사용자로 정하고, 대결자 재직 여부·최대 90일·범위(보안등급)를 서버가 검증한다.
 */
export const AgencySettings: React.FC = () => {
  const { userId, activeCompany, loadOrg, loadAgencies, createAgency, revokeAgency, formatUtcToLocal } = useGroupware();
  const [org, setOrg] = useState<OrgTree | null>(null);
  const [rows, setRows] = useState<ApprovalAgency[]>([]);
  const [agent, setAgent] = useState("");
  const [scope, setScope] = useState<SecurityLevel>("INTERNAL");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");

  const reload = useCallback(() => loadAgencies().then(setRows).catch(() => setRows([])), [loadAgencies]);
  useEffect(() => { void reload(); loadOrg().then(setOrg).catch(() => setOrg(null)); }, [reload, loadOrg, activeCompany]);

  const people = (org?.members ?? []).filter((m, i, arr) => m.userId !== userId && arr.findIndex((x) => x.userId === m.userId) === i);

  const save = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!agent || !to) { alert("대결자와 종료 시각을 입력하세요."); return; }
    try {
      // datetime-local 은 브라우저 현지 시각 → ISO(UTC)로 보낸다
      await createAgency(agent, scope, from ? new Date(from).toISOString() : new Date().toISOString(), new Date(to).toISOString());
      setAgent(""); setFrom(""); setTo("");
      await reload();
    } catch (err) {
      alert(`대결 설정이 거부되었습니다: ${err instanceof Error ? err.message : String(err)}`);
    }
  };

  const revoke = async (g: ApprovalAgency) => {
    if (!confirm(`${g.agencyName}님에게 맡긴 대결을 해제하시겠습니까?`)) return;
    try { await revokeAgency(g.agencyId); await reload(); } catch (err) { alert(String(err)); }
  };

  return (
    <div className="card" style={{ maxWidth: 760 }}>
      <div className="card-header"><span className="card-title">부재·대결 설정 ({activeCompany})</span></div>
      <form className="form-grid" onSubmit={(e) => void save(e)}>
        <div className="field">
          <label htmlFor="agency-user">대결자</label>
          <select id="agency-user" value={agent} onChange={(e) => setAgent(e.target.value)}>
            <option value="">선택</option>
            {people.map((m) => <option key={m.userId} value={m.userId}>{m.fullName} {m.positionTitle} ({m.userId})</option>)}
          </select>
        </div>
        <div className="field">
          <label htmlFor="agency-scope">대결 범위 (최대 보안등급)</label>
          <select id="agency-scope" value={scope} onChange={(e) => setScope(e.target.value as SecurityLevel)}>
            <option value="PUBLIC">PUBLIC</option>
            <option value="INTERNAL">INTERNAL</option>
            <option value="CONFIDENTIAL">CONFIDENTIAL</option>
          </select>
        </div>
        <div className="field">
          <label htmlFor="agency-from">시작 (비우면 지금)</label>
          <input id="agency-from" type="datetime-local" value={from} onChange={(e) => setFrom(e.target.value)} />
        </div>
        <div className="field">
          <label htmlFor="agency-to">종료 (최대 90일)</label>
          <input id="agency-to" type="datetime-local" required value={to} onChange={(e) => setTo(e.target.value)} />
        </div>
        <div><button type="submit" className="btn btn-primary">대결 지정</button></div>
      </form>

      <table className="table" style={{ marginTop: 14 }}>
        <thead><tr><th>위임자</th><th>대결자</th><th>범위</th><th>기간</th><th>상태</th><th /></tr></thead>
        <tbody>
          {rows.length === 0 && <tr><td colSpan={6} style={{ color: "#64748b" }}>대결 설정이 없습니다.</td></tr>}
          {rows.map((g) => (
            <tr key={g.agencyId}>
              <td>{g.granterName || memberLabel(org, g.granterUserId)}</td>
              <td>{g.agencyName || memberLabel(org, g.agencyUserId)}</td>
              <td>{g.scope}</td>
              <td>{formatUtcToLocal(g.validFromUtc)} ~ {formatUtcToLocal(g.validToUtc)}</td>
              <td><span className={`badge ${g.active ? "badge-green" : "badge-slate"}`}>{g.active ? "사용" : "해제"}</span></td>
              <td>{g.active && g.granterUserId === userId && <button type="button" className="btn btn-sm btn-danger" onClick={() => void revoke(g)}>해제</button>}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <p style={{ fontSize: 12, color: "#64748b" }}>대결자는 결재 대기 문서에서 "대결(위임)"으로 처리합니다. 실제 처리 가능 여부는 서버가 기간·범위로 판정합니다.</p>
    </div>
  );
};
