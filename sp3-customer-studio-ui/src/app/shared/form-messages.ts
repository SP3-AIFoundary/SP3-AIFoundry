import { AbstractControl } from '@angular/forms';

/** First human-readable message for a control's validation errors, or null when it is valid. */
export function validationMessage(control: AbstractControl, patternMessage = 'Invalid format.'): string | null {
  const e = control.errors;
  if (!e) return null;
  if (e['required']) return 'This field is required.';
  if (e['blank']) return 'This field must not be blank.';
  if (e['minlength']) return `Must be at least ${e['minlength'].requiredLength} characters.`;
  if (e['maxlength']) return `Must be at most ${e['maxlength'].requiredLength} characters.`;
  if (e['pattern']) return patternMessage;
  return 'Invalid value.';
}
