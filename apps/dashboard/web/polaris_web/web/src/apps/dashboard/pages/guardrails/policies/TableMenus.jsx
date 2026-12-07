import React, { useState } from "react";
import { ActionList, Button, Popover } from "@shopify/polaris";
import { HorizontalDotsMinor } from "@shopify/polaris-icons";

export function PopoverMenu({
  items,
  activator,
  preferredAlignment = "left",
  wrapperClassName,
}) {
  const [active, setActive] = useState(false);
  if (!items || items.length === 0) return null;

  const content = (
    <Popover
      active={active}
      preferredAlignment={preferredAlignment}
      activator={
        typeof activator === "function"
          ? activator({
              active,
              toggle: () => setActive((v) => !v),
              close: () => setActive(false),
            })
          : activator
      }
      onClose={() => setActive(false)}
    >
      <ActionList
        items={items.map((item) => ({
          ...item,
          onAction: () => {
            setActive(false);
            item.onAction?.();
          },
        }))}
      />
    </Popover>
  );

  if (wrapperClassName) {
    return <div className={wrapperClassName}>{content}</div>;
  }
  return content;
}

export function FilterMenu({ label, value, options, onChange }) {
  const selected = options.find((o) => o.value === value);
  const buttonLabel = value && selected ? `${label}: ${selected.label}` : label;
  const items = [
    {
      content: "All",
      active: !value,
      onAction: () => onChange(""),
    },
    ...options.map((o) => ({
      content: o.label,
      active: value === o.value,
      onAction: () => onChange(o.value),
    })),
  ];

  return (
    <PopoverMenu
      wrapperClassName="gp-filter"
      preferredAlignment="left"
      items={items}
      activator={({ toggle }) => (
        <Button disclosure onClick={toggle}>
          {buttonLabel}
        </Button>
      )}
    />
  );
}

export function RowMenu({ item, getActionsList }) {
  const sections = getActionsList?.(item) || [];
  const items = (sections[0]?.items || []).map((a) => ({
    content: a.content,
    destructive: a.destructive,
    onAction: a.onAction,
  }));

  return (
    <PopoverMenu
      preferredAlignment="right"
      items={items}
      activator={({ toggle }) => (
        <Button
          plain
          icon={HorizontalDotsMinor}
          accessibilityLabel={`More actions for ${item.originalData?.name || "policy"}`}
          onClick={(e) => {
            e.stopPropagation();
            toggle();
          }}
        />
      )}
    />
  );
}
