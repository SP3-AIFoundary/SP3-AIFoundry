import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, throwError } from 'rxjs';
import { toApiProblem } from '../../core/api/api-problem';
import { API_BASE_URL } from '../../core/config/api-config';
import { Page } from '../knowledge/knowledge.models';
import { AvailableAssistant, ChatResponse, ConversationDetail, ConversationSummary, Feedback, Rating } from './chat.models';

/** HTTP client for chat (/api/v1/assistants/{id}/chat, /conversations, /messages). Every error is converted to an ApiProblem. */
@Injectable({ providedIn: 'root' })
export class ChatApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  private conversationUrl(id: string): string {
    return `${this.base}/conversations/${encodeURIComponent(id)}`;
  }

  private feedbackUrl(messageId: string): string {
    return `${this.base}/messages/${encodeURIComponent(messageId)}/feedback`;
  }

  available(): Observable<AvailableAssistant[]> {
    return this.http.get<AvailableAssistant[]>(`${this.base}/assistants/available`).pipe(this.mapError());
  }

  /** {@code conversationId} null starts a new conversation. */
  ask(assistantId: string, conversationId: string | null, question: string): Observable<ChatResponse> {
    return this.http
      .post<ChatResponse>(`${this.base}/assistants/${encodeURIComponent(assistantId)}/chat`, { conversationId, question })
      .pipe(this.mapError());
  }

  retry(conversationId: string, messageId: string): Observable<ChatResponse> {
    return this.http
      .post<ChatResponse>(`${this.conversationUrl(conversationId)}/messages/${encodeURIComponent(messageId)}/retry`, null)
      .pipe(this.mapError());
  }

  conversations(page: number, size: number): Observable<Page<ConversationSummary>> {
    const params = new HttpParams().set('page', page).set('size', size);
    return this.http.get<Page<ConversationSummary>>(`${this.base}/conversations`, { params }).pipe(this.mapError());
  }

  conversation(id: string): Observable<ConversationDetail> {
    return this.http.get<ConversationDetail>(this.conversationUrl(id)).pipe(this.mapError());
  }

  rename(id: string, version: number, title: string): Observable<ConversationSummary> {
    return this.http
      .patch<ConversationSummary>(this.conversationUrl(id), { title }, { headers: new HttpHeaders({ 'If-Match': `"${version}"` }) })
      .pipe(this.mapError());
  }

  remove(id: string): Observable<void> {
    return this.http.delete<void>(this.conversationUrl(id)).pipe(this.mapError());
  }

  giveFeedback(messageId: string, rating: Rating, comment: string | null): Observable<Feedback> {
    return this.http.put<Feedback>(this.feedbackUrl(messageId), { rating, comment }).pipe(this.mapError());
  }

  removeFeedback(messageId: string): Observable<void> {
    return this.http.delete<void>(this.feedbackUrl(messageId)).pipe(this.mapError());
  }

  private mapError<T>() {
    return catchError<T, Observable<never>>((e: unknown) => throwError(() => toApiProblem(e)));
  }
}
