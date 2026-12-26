import { ChevronRight, Plus, Search } from "lucide-react";
import { type ReactNode, useId } from "react";

export function PageHeader({
  title,
  description,
  action,
  add,
  disabled,
}: {
  title: string;
  description: string;
  action: string;
  add: () => void;
  disabled?: boolean;
}) {
  return (
    <div className="page-heading">
      <h1>{title}</h1>
      <button type="button" className="primary" disabled={disabled} onClick={add}>
        <Plus />
        {action}
      </button>
      <p>{description}</p>
    </div>
  );
}

export function DirectorySearch({
  name,
  query,
  change,
}: {
  name: string;
  query: string;
  change: (q: string) => void;
}) {
  return (
    <label className="search">
      <Search />
      <input
        type="search"
        aria-label={name}
        placeholder={name}
        value={query}
        onChange={(e) => change(e.target.value)}
      />
    </label>
  );
}

export function Directory({
  name,
  access,
  status,
  children,
}: {
  name: string;
  access: string;
  status: string;
  children: ReactNode;
}) {
  return (
    <div className="roster">
      <div className="roster-line roster-heading" aria-hidden="true">
        <span>{name}</span>
        <span>{access}</span>
        <span>{status}</span>
      </div>
      {children}
    </div>
  );
}

export function DirectoryRow({
  name,
  detail,
  avatar,
  access,
  accessLabel = "Profiles",
  status,
  onClick,
  children,
  expanded,
}: {
  name: string;
  detail: string;
  avatar: ReactNode;
  access: ReactNode;
  accessLabel?: string;
  status: ReactNode;
  onClick: () => void;
  children?: ReactNode;
  expanded?: boolean;
}) {
  const id = useId();
  return (
    <div className="roster-entry">
      <button
        type="button"
        className="roster-line"
        aria-label={"Manage " + name}
        aria-expanded={expanded}
        aria-controls={expanded ? id + "-actions" : undefined}
        aria-describedby={id + "-detail " + id + "-access " + id + "-status"}
        onClick={onClick}
      >
        <span className="account-title">
          {avatar}
          <span>
            <strong>{name}</strong>
            <small id={id + "-detail"}>{detail}</small>
          </span>
        </span>
        <span className="roster-access" id={id + "-access"}>
          <span>{accessLabel} · </span>
          {access}
        </span>
        <span className="roster-status" id={id + "-status"}>
          {status}
        </span>
        <ChevronRight />
      </button>
      {expanded && (
        <div id={id + "-actions"} className="user-editor">
          {children}
        </div>
      )}
    </div>
  );
}

export function Avatar({ name, color }: { name: string; color: string }) {
  return (
    <span aria-hidden="true" className="dash-avatar" data-color={color}>
      {Array.from(name)[0]?.toUpperCase()}
    </span>
  );
}

export function names(items: string[]) {
  if (!items.length) return "None assigned";
  return items.slice(0, 2).join(", ") + (items.length > 2 ? " +" + (items.length - 2) : "");
}
