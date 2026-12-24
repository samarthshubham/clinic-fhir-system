export type MessageSender = 'patient' | 'practitioner';

export interface MessageThreadSummary {
  id: string;
  patientId: string;
  patientName: string | null;
  topic: string | null;
  status: 'open' | 'resolved';
  lastMessageAt: string | null;
  lastMessagePreview: string | null;
  lastSenderType: MessageSender;
  unreadCount: number;
  careTeamName: string | null;
}

export interface Message {
  id: string;
  senderType: MessageSender;
  senderName: string | null;
  text: string | null;
  sentAt: string | null;
  readAt: string | null;
}

export interface MessageThread extends MessageThreadSummary {
  messages: Message[];
}

export interface MessageThreadPage {
  items: MessageThreadSummary[];
  total: number;
}
