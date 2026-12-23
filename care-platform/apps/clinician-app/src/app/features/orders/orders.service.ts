import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Worklist, WorklistView } from './orders.model';

@Injectable({ providedIn: 'root' })
export class OrdersService {
  private readonly http = inject(HttpClient);

  worklist(view: WorklistView) {
    return this.http.get<Worklist>('/api/orders/worklist', {
      params: { view },
    });
  }
}
