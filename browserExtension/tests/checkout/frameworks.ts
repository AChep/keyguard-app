// This entry is built only for browser tests. Each component owns the input values
// and must commit its model before the runner checks the DOM.
import "@angular/compiler";
import { Component, signal } from "@angular/core";
import { bootstrapApplication } from "@angular/platform-browser";
import { createElement, useLayoutEffect, useState } from "react";
import { flushSync } from "react-dom";
import { createRoot } from "react-dom/client";
import { createApp, h, ref } from "vue";
import type { Checkout } from "./cases";

type Scenario = NonNullable<Checkout["framework"]>;
const fields = ["cc-number", "cc-exp", "cc-csc"];
const initial = ["", "", ""];
let readModel = () => initial;
export function committed() {
  const model = readModel();
  const inputs = Array.from(document.querySelectorAll("payment-form input"));
  return (
    inputs.length === fields.length &&
    inputs.every((input, i) => input instanceof HTMLInputElement && !input.hidden && input.value === model[i])
  );
}

export async function mount({ engine, behavior }: Scenario) {
  const host = document.querySelector("payment-form")!;
  function update(values: string[], i: number, event: Event) {
    const next = [...values];
    const value = (event.target as HTMLInputElement).value;
    next[i] = behavior === "mask" && i === 0 ? value.replace(/(\d{4})(?=\d)/g, "$1-") : value;
    return next;
  }
  function hidden(values: string[], i: number) {
    return behavior === "reveal" && i === 2 && !values[0];
  }

  if (engine === "react") {
    function Form() {
      const [values, setValues] = useState(initial);
      useLayoutEffect(() => {
        readModel = () => values;
      }, [values]);
      return createElement(
        "form",
        null,
        fields.map((autoComplete, i) =>
          createElement("input", {
            key: autoComplete,
            autoComplete,
            hidden: hidden(values, i),
            value: values[i],
            onChange: (e: React.ChangeEvent<HTMLInputElement>) => setValues(update(values, i, e.nativeEvent)),
          }),
        ),
      );
    }
    const root = createRoot(host);
    flushSync(() => root.render(createElement(Form)));
  } else if (engine === "vue") {
    createApp({
      setup() {
        const values = ref(initial);
        readModel = () => values.value;
        return () =>
          h(
            "form",
            fields.map((autocomplete, i) =>
              h("input", {
                autocomplete,
                hidden: hidden(values.value, i),
                value: values.value[i],
                onInput: (e: Event) => (values.value = update(values.value, i, e)),
              }),
            ),
          );
      },
    }).mount(host);
  } else {
    class Form {
      fields = fields;
      values = signal(initial);
      hidden = hidden;
      write(i: number, event: Event) {
        this.values.update((v) => update(v, i, event));
      }
    }
    Component({
      selector: "payment-form",
      template: `<form>@for (field of fields; track field; let i=$index) {
        <input [attr.autocomplete]="field" [hidden]="hidden(values(),i)" [value]="values()[i]" (input)="write(i,$event)">
      }</form>`,
    })(Form);
    const app = await bootstrapApplication(Form);
    const instance = app.components[0]!.instance as Form;
    readModel = () => instance.values();
  }
}
