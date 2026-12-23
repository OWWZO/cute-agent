export function ToolDetailField({
  label,
  value,
  mono = false,
}: {
  label: string;
  value: string;
  mono?: boolean;
}) {
  return (
    <div className="space-y-1">
      <dt className="text-ui-base font-normal text-foreground-subtle">
        {label}
      </dt>
      <dd
        className={
          mono
            ? "whitespace-pre-wrap break-words font-mono text-ui-sm leading-5 text-foreground"
            : "whitespace-pre-wrap break-words text-ui-base leading-5 text-foreground"
        }
      >
        {value}
      </dd>
    </div>
  );
}
