import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { OrdersService } from './orders.service';

describe('OrdersService', () => {
  it('should ask for one view of the worklist', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });

    TestBed.inject(OrdersService).worklist('completed').subscribe();

    const http = TestBed.inject(HttpTestingController);
    const request = http.expectOne('/api/orders/worklist?view=completed');
    expect(request.request.method).toBe('GET');
    http.verify();
  });
});
