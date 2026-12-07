import React, { useEffect, useRef } from "react";
import { EditorContent, useEditor } from "@tiptap/react";
import StarterKit from "@tiptap/starter-kit";
import { BackgroundColor, Color, TextStyle } from "@tiptap/extension-text-style";
import TextAlign from "@tiptap/extension-text-align";
import { TableKit } from "@tiptap/extension-table";

/** 서식 있는 글 편집기. 값은 HTML 문자열, 비었으면 "" (서버가 저장 때 다시 정화한다) */
export const RichTextEditor: React.FC<{ value: string; onChange?: (html: string) => void; label: string; readOnly?: boolean }> =
  ({ value, onChange, label, readOnly }) => {
    const last = useRef(value);
    const editor = useEditor({
      extensions: [
        StarterKit.configure({ link: { openOnClick: false } }),
        TextStyle, Color, BackgroundColor,
        TextAlign.configure({ types: ["heading", "paragraph"] }),
        TableKit,
      ],
      content: value,
      editable: !readOnly,
      editorProps: { attributes: { role: "textbox", "aria-multiline": "true", "aria-label": label, class: "rte-content" } },
      onUpdate: ({ editor: ed }) => {
        const html = ed.isEmpty ? "" : ed.getHTML();
        last.current = html;
        onChange?.(html);
      },
    });
    // 바깥에서 값이 바뀌면(초안 불러오기, 미리보기 갱신) 편집기에 반영
    useEffect(() => {
      if (editor && value !== last.current) { last.current = value; editor.commands.setContent(value, { emitUpdate: false }); }
    }, [editor, value]);
    useEffect(() => { editor?.setEditable(!readOnly); }, [editor, readOnly]);
    if (!editor) return null;
    const c = () => editor.chain().focus();
    const Btn = (text: string, title: string, run: () => void, active = false) => (
      <button type="button" className={`btn btn-sm${active ? " btn-primary" : ""}`} title={title} aria-label={title} aria-pressed={active} onClick={run}>{text}</button>
    );
    const setLink = () => {
      const url = window.prompt("링크 주소 (http, https, mailto)", editor.getAttributes("link").href ?? "");
      if (url === null) return;
      if (url === "") c().unsetLink().run();
      else if (/^(https?:\/\/|mailto:)/i.test(url)) c().setLink({ href: url }).run();
      else alert("http, https, mailto 주소만 넣을 수 있습니다.");
    };
    return (
      <div className={`rte${readOnly ? " rte-readonly" : ""}`}>
        {!readOnly && (
          <div className="rte-toolbar" role="toolbar" aria-label={`${label} 서식`}>
            {Btn("↶", "되돌리기", () => c().undo().run())}
            {Btn("↷", "다시 실행", () => c().redo().run())}
            {Btn("B", "굵게", () => c().toggleBold().run(), editor.isActive("bold"))}
            {Btn("I", "기울임", () => c().toggleItalic().run(), editor.isActive("italic"))}
            {Btn("U", "밑줄", () => c().toggleUnderline().run(), editor.isActive("underline"))}
            {Btn("S", "취소선", () => c().toggleStrike().run(), editor.isActive("strike"))}
            <input type="color" aria-label="글자색" title="글자색" onChange={(e) => c().setColor(e.target.value).run()} />
            <input type="color" aria-label="배경색(형광펜)" title="배경색(형광펜)" defaultValue="#ffff00" onChange={(e) => c().setBackgroundColor(e.target.value).run()} />
            {Btn("◧", "왼쪽 정렬", () => c().setTextAlign("left").run())}
            {Btn("▥", "가운데 정렬", () => c().setTextAlign("center").run())}
            {Btn("◨", "오른쪽 정렬", () => c().setTextAlign("right").run())}
            {Btn("•", "글머리 기호", () => c().toggleBulletList().run(), editor.isActive("bulletList"))}
            {Btn("1.", "번호 목록", () => c().toggleOrderedList().run(), editor.isActive("orderedList"))}
            {Btn("표", "표 삽입", () => c().insertTable({ rows: 3, cols: 3, withHeaderRow: true }).run())}
            {Btn("+행", "행 추가", () => c().addRowAfter().run())}
            {Btn("+열", "열 추가", () => c().addColumnAfter().run())}
            {Btn("표삭제", "표 삭제", () => c().deleteTable().run())}
            {Btn("링크", "링크", setLink, editor.isActive("link"))}
          </div>
        )}
        <EditorContent editor={editor} />
      </div>
    );
  };
