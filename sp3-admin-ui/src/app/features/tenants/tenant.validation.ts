import { AbstractControl, ValidationErrors } from '@angular/forms';

/**
 * Client-side mirrors of the API rules, for fast feedback only. The server is authoritative and its errors are
 * always shown too (reserved slugs, duplicates, etc. can only be decided server-side).
 */
export const SLUG_PATTERN = /^[a-z0-9]+(-[a-z0-9]+)*$/;
export const EMAIL_PATTERN = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;

export const LIMITS = {
  nameMax: 200,
  slugMin: 3,
  slugMax: 63,
  descriptionMax: 2000,
  emailMax: 320,
  reasonMax: 500,
} as const;

export function notBlank(control: AbstractControl): ValidationErrors | null {
  const value = control.value;
  return typeof value === 'string' && value.length > 0 && value.trim().length === 0 ? { blank: true } : null;
}
