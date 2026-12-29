import { ChangeDetectionStrategy, Component, input, model } from '@angular/core';
import { LIMIT_DEFS, LimitInputs, OVERAGE_KEY } from './subscription.rules';

/**
 * One input per limit. Blank means "no limit" (for a plan) or "as the plan says" (for a tenant override); the caller says which
 * through {@link blankMeans}. The text is turned into numbers by parseLimitInputs, which also reports problems per limit.
 */
@Component({
  selector: 'app-limits-editor',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <fieldset class="limits">
      <legend>{{ legend() }}</legend>
      @for (def of defs; track def.key) {
        <div class="field">
          <label [for]="idPrefix() + '-' + def.key">{{ def.label }}</label>
          <input
            [id]="idPrefix() + '-' + def.key"
            inputmode="numeric"
            autocomplete="off"
            [value]="value().values[def.key] ?? ''"
            [attr.placeholder]="blankMeans()"
            [attr.aria-invalid]="errors()[def.key] ? 'true' : null"
            [attr.aria-describedby]="idPrefix() + '-' + def.key + '-h'"
            (input)="setValue(def.key, $any($event.target).value)"
          />
          <p class="hint" [id]="idPrefix() + '-' + def.key + '-h'">{{ def.hint }}</p>
          @if (errors()[def.key]; as msg) {
            <p class="error-text">{{ msg }}</p>
          }
        </div>
      }
      <div class="field">
        <label [for]="idPrefix() + '-overage'">When a token allowance is used up</label>
        <select [id]="idPrefix() + '-overage'" [value]="value().overage" (change)="setOverage($any($event.target).value)">
          <option value="">{{ blankMeans() === 'As the plan' ? 'As the plan says' : 'Stop (default)' }}</option>
          <option value="BLOCK">Stop new requests</option>
          <option value="ALLOW">Keep going and only record the use</option>
        </select>
        @if (errors()[overageKey]; as msg) {
          <p class="error-text">{{ msg }}</p>
        }
      </div>
    </fieldset>
  `,
})
export class LimitsEditor {
  readonly value = model.required<LimitInputs>();
  readonly errors = input<Record<string, string>>({});
  readonly idPrefix = input('limits');
  readonly legend = input('Limits');
  readonly blankMeans = input('No limit');

  protected readonly defs = LIMIT_DEFS;
  protected readonly overageKey = OVERAGE_KEY;

  protected setValue(key: string, text: string): void {
    this.value.update((v) => ({ ...v, values: { ...v.values, [key]: text } }));
  }

  protected setOverage(text: string): void {
    this.value.update((v) => ({ ...v, overage: text === 'BLOCK' || text === 'ALLOW' ? text : '' }));
  }
}
