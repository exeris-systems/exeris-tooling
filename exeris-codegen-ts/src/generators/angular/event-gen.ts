/**
 * Angular Event Subscription Handler Generator
 *
 * Generates event subscription handlers for real-time updates.
 * Features:
 * - SSE/WebSocket/WebTransport support
 * - Automatic reconnection
 * - Toast notifications
 * - Screen reader announcements (a11y)
 * - i18n-ready messages
 */

import type { DomainMetadata, DomainEventMetadata } from '../../models/domain-model.js';
import type { GeneratorConfig } from '../../config.js';
import type { CodeGenerator, GeneratedFile, GeneratorContext } from '../../core/generator-registry.js';
import type { BackendType } from '../../core/backend-strategy.js';
import { DslMapper } from '../../models/dsl-mapper.js';
import { tsSingleQuoted } from './ts-literal.js';
import { fileHeader } from '../file-header.js';
import { publishedPayloadFields } from './event-payload.js';
import { mapScopedType, typeOnlyImports, typeScopeOf, type TypeScope } from '../../core/type-references.js';


/**
 * **No `$localize` in emitted output.** The announcer strings do not use `$localize` tagged
 * templates. `$localize` is a global that exists only when the consumer adds `@angular/localize`
 * to their dependencies and to `polyfills` in `angular.json` — but the emitted app declares
 * `"polyfills": []` and has no such dependency. Tooling emits no dependency the consumer did not
 * ask for, so emitted code that silently requires one violates ADR-060 (the rule applied to
 * slf4j on the Java side, and the one `store-gen` records).
 */
export class EventHandlerGenerator implements CodeGenerator {
  readonly name = 'EventHandlerGenerator';
  readonly artifactType = 'EVENT' as const;
  readonly supportedBackends: BackendType[] = ['KERNEL'];

  generate(domain: DomainMetadata, context: GeneratorContext): GeneratedFile | null {
    // Only generate for domains with events
    if (!domain.events || domain.events.length === 0) {
      return null;
    }

    const kebab = DslMapper.toKebabCase(domain.entityName);
    const content = this.generateEventHandlerContent(domain, context);

    return {
      path: `events/${kebab}.events.ts`,
      content,
      artifactType: 'EVENT',
      overwritable: true,
    };
  }

  generateAggregate(domains: DomainMetadata[], context: GeneratorContext): GeneratedFile[] {
    // Generate central event bus service
    const domainsWithEvents = domains.filter(d => d.events && d.events.length > 0);

    const endpoint = context.config.eventBusEndpoint;
    if (domainsWithEvents.length === 0 || endpoint === undefined) {
      return [];
    }

    return [
      {
        path: 'events/event-bus.service.ts',
        content: this.generateEventBusService(endpoint),
        artifactType: 'EVENT',
        overwritable: true,
      },
    ];
  }

  private generateEventHandlerContent(domain: DomainMetadata, context: GeneratorContext): string {
    const { entityName, events = [] } = domain;
    const scope = typeScopeOf(context);

    const eventTypes = events.map(e => `'${e.name}'`).join(' | ');
    const eventInterfaces = this.generateEventInterfaces(events, domain, scope);
    // The enums and entities the payload interfaces name.
    const payloadImports = typeOnlyImports(payloadFieldTypes(domain), scope, '../types');
    const eventHandlers = this.generateEventHandlers(events, entityName);

    return `${fileHeader({
      title: `${entityName} Event Handlers`,
      lead: ['', `Handles domain events for ${entityName} entity.`, 'Provides real-time UI updates via SSE/WebSocket.', ''],
      blank: 'spaced',
    })}

import { 
  Injectable, 
  inject, 
  signal, 
  computed,
  DestroyRef,
  NgZone,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { LiveAnnouncer } from '@angular/cdk/a11y';
import { Subject, Observable, filter, map } from 'rxjs';
import { EventBusService, DomainEvent } from './event-bus.service';${payloadImports.map((line) => `\n${line}`).join('')}

// ============================================================================
// Event Types
// ============================================================================

export type ${entityName}EventType = ${eventTypes || "'UNKNOWN'"};

${eventInterfaces}

export type ${entityName}Event = 
${events.map(e => `  | ${entityName}${this.toPascalCase(e.name)}Event`).join('\n') || '  | never'};

// ============================================================================
// Event Handler Service
// ============================================================================

@Injectable({ providedIn: 'root' })
export class ${entityName}EventHandler {
  private readonly eventBus = inject(EventBusService);
  private readonly liveAnnouncer = inject(LiveAnnouncer);
  private readonly destroyRef = inject(DestroyRef);
  private readonly zone = inject(NgZone);

  // ═══════════════════════════════════════════════════════════════════════════
  // Event Subjects
  // ═══════════════════════════════════════════════════════════════════════════

${events.map(e => `  private readonly _${DslMapper.toCamelCase(e.name)} = new Subject<${entityName}${this.toPascalCase(e.name)}Event>();`).join('\n')}

  // ═══════════════════════════════════════════════════════════════════════════
  // Public Event Observables
  // ═══════════════════════════════════════════════════════════════════════════

${events.map(e => `  /** Observable for ${e.name} events */
  readonly ${DslMapper.toCamelCase(e.name)}$ = this._${DslMapper.toCamelCase(e.name)}.asObservable();`).join('\n\n')}

  // ═══════════════════════════════════════════════════════════════════════════
  // State Signals
  // ═══════════════════════════════════════════════════════════════════════════

  /** Total events received count */
  private readonly _eventCount = signal(0);
  readonly eventCount = this._eventCount.asReadonly();

  /** Last received event */
  private readonly _lastEvent = signal<${entityName}Event | null>(null);
  readonly lastEvent = this._lastEvent.asReadonly();

  /** Events received in current session */
  private readonly _recentEvents = signal<${entityName}Event[]>([]);
  readonly recentEvents = this._recentEvents.asReadonly();

  /** Maximum recent events to keep */
  private readonly maxRecentEvents = 50;

  // ═══════════════════════════════════════════════════════════════════════════
  // Initialization
  // ═══════════════════════════════════════════════════════════════════════════

  constructor() {
    this.subscribeToEvents();
  }

  private subscribeToEvents(): void {
    // Subscribe to all ${entityName} events
    this.eventBus.events$
      .pipe(
        filter(event => event.aggregateType === '${entityName}'),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe(event => {
        this.zone.run(() => {
          this.handleEvent(event);
        });
      });
  }

  // ═══════════════════════════════════════════════════════════════════════════
  // Event Handling
  // ═══════════════════════════════════════════════════════════════════════════

  private handleEvent(event: DomainEvent): void {
    const typedEvent = this.parseEvent(event);
    if (!typedEvent) return;

    // Update state
    this._eventCount.update(n => n + 1);
    this._lastEvent.set(typedEvent);
    this._recentEvents.update(events => {
      const updated = [typedEvent, ...events];
      return updated.slice(0, this.maxRecentEvents);
    });

    // Dispatch to specific subject
    this.dispatchEvent(typedEvent);
  }

  private parseEvent(event: DomainEvent): ${entityName}Event | null {
    const baseEvent = {
      id: event.id,
      aggregateId: event.aggregateId,
      aggregateType: event.aggregateType,
    };

    switch (event.eventType) {
${eventHandlers}
      default:
        console.warn(\`Unknown ${entityName} event type: \${event.eventType}\`);
        return null;
    }
  }

  private dispatchEvent(event: ${entityName}Event): void {
    switch (event.type) {
${events.map(e => `      case '${e.name}':
        this._${DslMapper.toCamelCase(e.name)}.next(event as ${entityName}${this.toPascalCase(e.name)}Event);
        this.announce${this.toPascalCase(e.name)}(event as ${entityName}${this.toPascalCase(e.name)}Event);
        break;`).join('\n')}
    }
  }

  // ═══════════════════════════════════════════════════════════════════════════
  // Accessibility Announcements
  // ═══════════════════════════════════════════════════════════════════════════

${events.map(e => this.generateAnnouncementMethod(e, entityName)).join('\n\n')}

  // ═══════════════════════════════════════════════════════════════════════════
  // Public API
  // ═══════════════════════════════════════════════════════════════════════════

  /**
   * Get observable for specific event type.
   */
  on<T extends ${entityName}EventType>(
    eventType: T
  ): Observable<Extract<${entityName}Event, { type: T }>> {
    switch (eventType) {
${events.map(e => `      case '${e.name}':
        return this._${DslMapper.toCamelCase(e.name)}.asObservable() as Observable<Extract<${entityName}Event, { type: T }>>;`).join('\n')}
      default:
        throw new Error(\`Unknown event type: \${eventType}\`);
    }
  }

  /**
   * Clear recent events history.
   */
  clearHistory(): void {
    this._recentEvents.set([]);
    this._eventCount.set(0);
  }
}
`;
  }

  private generateEventInterfaces(events: DomainEventMetadata[], domain: DomainMetadata, scope: TypeScope): string {
    const entityName = domain.entityName;
    // The Payload + Event interfaces MUST be entity-prefixed —
    // every other code-emission site in this generator
    // (Subject<…>, dispatchEvent cast, announce* parameter, the
    // <Entity>Event union members) uses the
    // ${entityName}${pascalName}Event form. Without the prefix,
    // generated TypeScript references undeclared identifiers and
    // fails tsc --noEmit on every event-handler file.
    return events.map(event => {
      const pascalName = this.toPascalCase(event.name);
      // Exactly the components of the Java payload record.
      const fields = publishedPayloadFields(event, domain);
      const payloadFields = fields
        .map(field => `    /** Component \`${field.name}\` of the JSON payload the generated publisher sends. */\n    ${field.name}: ${mapScopedType(field.type, scope).tsType};`)
        .join('\n');
      const payloadDoc = fields.length === 0
        ? ` * The generated \`${entityName}EventPublisher\` sends an empty payload for a \`${event.name}\` event,\n`
          + ' * so it declares no Java payload record and this interface has no member.'
        : ` * The JSON payload the generated \`${entityName}EventPublisher\` sends for a \`${event.name}\` event.\n`
          + ` * It declares the components of the Java record \`${this.payloadRecordName(event, entityName)}\` and no other member.`;

      return `/**
${payloadDoc}
 */
export interface ${entityName}${pascalName}Payload {
${payloadFields || '    // No additional payload fields'}
}

/**
 * A \`${event.name}\` event of ${entityName}, as the feed the application connects to the event bus
 * delivers it. The frame members come from the kernel's event descriptor through that feed;
 * \`payload\` is the JSON the generated publisher sends.
 */
export interface ${entityName}${pascalName}Event {
  /** The \`@DomainEvent\` name \`${event.name}\`; the feed's \`eventType\` carries it. */
  type: '${event.name}';
  /** The feed's \`id\`, taken from \`EventDescriptor.toEventUuid()\`. */
  id: string;
  /** The feed's \`aggregateId\`, taken from \`EventDescriptor.toStreamUuid()\`. */
  aggregateId: string;
  /** The feed's \`aggregateType\`, the name of the entity, \`${entityName}\`. */
  aggregateType: string;
  /** The feed's \`payload\`: the payload bytes the generated publisher sends, parsed as JSON. */
  payload: ${entityName}${pascalName}Payload;
}`;
    }).join('\n\n');
  }

  /** The Java payload record the publisher declares: \`KernelEventSupport.eventName\` plus \`Payload\`. */
  private payloadRecordName(event: DomainEventMetadata, entityName: string): string {
    const raw = event.name;
    const eventName = raw.trim() === '' ? `${entityName}Event` : raw.endsWith('Event') ? raw : `${raw}Event`;
    return `${eventName}Payload`;
  }

  private generateEventHandlers(events: DomainEventMetadata[], entityName: string): string {
    return events.map(event => {
      const pascalName = this.toPascalCase(event.name);
      return `      case '${event.name}':
        return {
          ...baseEvent,
          type: '${event.name}' as const,
          payload: event.payload as ${entityName}${pascalName}Payload,
        };`;
    }).join('\n');
  }

  private generateAnnouncementMethod(event: DomainEventMetadata, entityName: string): string {
    const pascalName = this.toPascalCase(event.name);

    // Determine announcement priority based on event name
    const isDestructive = event.name.toLowerCase().includes('deleted') ||
                         event.name.toLowerCase().includes('removed') ||
                         event.name.toLowerCase().includes('failed');
    const priority = isDestructive ? 'assertive' : 'polite';

    return `  private announce${pascalName}(event: ${entityName}${pascalName}Event): void {
    const message = '${tsSingleQuoted(this.humanize(event.name))}';
    this.liveAnnouncer.announce(message, '${priority}');
  }`;
  }

  private generateEventBusService(endpoint: string): string {
    return `${fileHeader({
      title: 'Central Event Bus Service',
      lead: ['', 'Manages real-time event subscriptions via SSE/WebSocket/WebTransport.', 'Provides a unified event stream for all domain events.', ''],
      blank: 'spaced',
    })}

import { 
  Injectable, 
  inject, 
  signal, 
  computed,
  DestroyRef,
  NgZone,
  OnDestroy,
} from '@angular/core';
import { Subject, BehaviorSubject, Observable, timer, retry, takeUntil } from 'rxjs';
import { HttpClient } from '@angular/common/http';
import { LiveAnnouncer } from '@angular/cdk/a11y';

// ============================================================================
// Types
// ============================================================================

export type ConnectionState = 'DISCONNECTED' | 'CONNECTING' | 'CONNECTED' | 'RECONNECTING' | 'ERROR';

/**
 * One frame of the feed the application connects to the event bus. The JSON the generated
 * publisher encodes is only the payload; a feed takes the other members from the kernel's event
 * descriptor. The feed sends unnamed frames, because the bus reads \`onmessage\`.
 */
export interface DomainEvent {
  /** The event ID, taken from \`EventDescriptor.toEventUuid()\`. */
  id: string;
  /** The event type name, the \`@DomainEvent\` name (the frame name of a generated stream route). */
  eventType: string;
  /** The aggregate ID (entity ID), taken from \`EventDescriptor.toStreamUuid()\`. */
  aggregateId: string;
  /** The aggregate type, the name of the entity. */
  aggregateType: string;
  /** The payload bytes the generated publisher sends, parsed as JSON. */
  payload: unknown;
}

export interface EventBusConfig {
  /** Event stream endpoint, from the \`eventBusEndpoint\` generator setting. */
  endpoint: string;
  /** Reconnection attempts, the generated default. */
  reconnectAttempts: number;
  /** Initial reconnect delay in ms, the generated default. */
  reconnectDelay: number;
  /** Heartbeat interval in ms, the generated default. */
  heartbeatInterval: number;
}

// ============================================================================
// Default Configuration
// ============================================================================

const DEFAULT_CONFIG: EventBusConfig = {
  endpoint: '${tsSingleQuoted(endpoint)}',
  reconnectAttempts: 5,
  reconnectDelay: 1000,
  heartbeatInterval: 30000,
};

// ============================================================================
// Event Bus Service
// ============================================================================

/**
 * Connects to the event feed at the configured endpoint and republishes each unnamed frame as a
 * \`DomainEvent\`. The feed supplies the frame members; \`payload\` is the JSON the generated
 * publisher sends.
 */
@Injectable({ providedIn: 'root' })
export class EventBusService implements OnDestroy {
  private readonly http = inject(HttpClient);
  private readonly destroyRef = inject(DestroyRef);
  private readonly zone = inject(NgZone);
  private readonly liveAnnouncer = inject(LiveAnnouncer);

  private readonly config = DEFAULT_CONFIG;

  // ═══════════════════════════════════════════════════════════════════════════
  // State
  // ═══════════════════════════════════════════════════════════════════════════

  private eventSource: EventSource | null = null;
  private readonly destroy$ = new Subject<void>();
  private reconnectAttempt = 0;

  // Event subjects
  private readonly _events = new Subject<DomainEvent>();
  private readonly _connectionState = new BehaviorSubject<ConnectionState>('DISCONNECTED');
  private readonly _lastEventTime = signal<Date | null>(null);
  private readonly _eventCount = signal(0);

  // ═══════════════════════════════════════════════════════════════════════════
  // Public API
  // ═══════════════════════════════════════════════════════════════════════════

  /** Every \`DomainEvent\` frame the feed delivers, parsed from the frame's JSON. */
  readonly events$ = this._events.asObservable();

  /** Current connection state */
  readonly connectionState$ = this._connectionState.asObservable();

  /** Current connection state as signal */
  readonly connectionState = computed(() => this._connectionState.getValue());

  /** Last event received time */
  readonly lastEventTime = this._lastEventTime.asReadonly();

  /** Total events received */
  readonly eventCount = this._eventCount.asReadonly();

  /** Whether connected */
  readonly isConnected = computed(() => this._connectionState.getValue() === 'CONNECTED');

  // ═══════════════════════════════════════════════════════════════════════════
  // Connection Management
  // ═══════════════════════════════════════════════════════════════════════════

  /**
   * Connect to event stream.
   */
  connect(): void {
    if (this.eventSource) {
      return; // Already connected
    }

    this._connectionState.next('CONNECTING');

    try {
      this.eventSource = new EventSource(this.config.endpoint, {
        withCredentials: true,
      });

      this.eventSource.onopen = () => {
        this.zone.run(() => {
          this._connectionState.next('CONNECTED');
          this.reconnectAttempt = 0;
          this.liveAnnouncer.announce(
            'Connected to event stream',
            'polite'
          );
        });
      };

      this.eventSource.onmessage = (event) => {
        this.zone.run(() => {
          try {
            const domainEvent = JSON.parse(event.data) as DomainEvent;
            this._events.next(domainEvent);
            this._lastEventTime.set(new Date());
            this._eventCount.update(n => n + 1);
          } catch (err) {
            console.error('Failed to parse event:', err);
          }
        });
      };

      this.eventSource.onerror = (error) => {
        this.zone.run(() => {
          console.error('EventSource error:', error);
          this.handleConnectionError();
        });
      };

      // Handle specific event types
      this.eventSource.addEventListener('heartbeat', () => {
        // Heartbeat received - connection is alive
      });

    } catch (err) {
      console.error('Failed to create EventSource:', err);
      this._connectionState.next('ERROR');
    }
  }

  /**
   * Disconnect from event stream.
   */
  disconnect(): void {
    if (this.eventSource) {
      this.eventSource.close();
      this.eventSource = null;
    }
    this._connectionState.next('DISCONNECTED');
  }

  /**
   * Force reconnection.
   */
  reconnect(): void {
    this.disconnect();
    this.connect();
  }

  // ═══════════════════════════════════════════════════════════════════════════
  // Subscription Helpers
  // ═══════════════════════════════════════════════════════════════════════════

  /**
   * Subscribe to events for a specific aggregate type.
   *
   * @param aggregateType - matched against the feed frame's \`aggregateType\`, the entity name
   */
  forAggregate(aggregateType: string): Observable<DomainEvent> {
    return this.events$.pipe(
      takeUntil(this.destroy$),
      filter((event): event is DomainEvent => event.aggregateType === aggregateType)
    );
  }

  /**
   * Subscribe to events for a specific aggregate instance.
   *
   * @param aggregateType - matched against the feed frame's \`aggregateType\`, the entity name
   * @param aggregateId - matched against the feed frame's \`aggregateId\`, the stream UUID
   */
  forAggregateInstance(aggregateType: string, aggregateId: string): Observable<DomainEvent> {
    return this.events$.pipe(
      takeUntil(this.destroy$),
      filter((event): event is DomainEvent => 
        event.aggregateType === aggregateType && event.aggregateId === aggregateId
      )
    );
  }

  /**
   * Subscribe to a specific event type.
   *
   * @param eventType - matched against the feed frame's \`eventType\`, the \`@DomainEvent\` name
   */
  forEventType(eventType: string): Observable<DomainEvent> {
    return this.events$.pipe(
      takeUntil(this.destroy$),
      filter((event): event is DomainEvent => event.eventType === eventType)
    );
  }

  // ═══════════════════════════════════════════════════════════════════════════
  // Private Methods
  // ═══════════════════════════════════════════════════════════════════════════

  private handleConnectionError(): void {
    this.disconnect();

    if (this.reconnectAttempt < this.config.reconnectAttempts) {
      this._connectionState.next('RECONNECTING');
      this.reconnectAttempt++;
      
      const delay = this.config.reconnectDelay * Math.pow(2, this.reconnectAttempt - 1);
      
      setTimeout(() => {
        this.connect();
      }, delay);
    } else {
      this._connectionState.next('ERROR');
      this.liveAnnouncer.announce(
        'Failed to connect to event stream',
        'assertive'
      );
    }
  }

  // ═══════════════════════════════════════════════════════════════════════════
  // Lifecycle
  // ═══════════════════════════════════════════════════════════════════════════

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
    this.disconnect();
  }
}

// ============================================================================
// Helper Functions
// ============================================================================

/**
 * Filter operator for specific event types.
 */
function filter<T>(predicate: (value: T) => boolean): (source: Observable<T>) => Observable<T> {
  return (source: Observable<T>) => new Observable(subscriber => {
    return source.subscribe({
      next: value => {
        if (predicate(value)) {
          subscriber.next(value);
        }
      },
      error: err => subscriber.error(err),
      complete: () => subscriber.complete(),
    });
  });
}
`;
  }

  private toPascalCase(name: string): string {
    return name
      .replace(/[-_](.)/g, (_, c) => c.toUpperCase())
      .replace(/^(.)/, (_, c) => c.toUpperCase());
  }

  private humanize(name: string): string {
    return name
      .replace(/([A-Z])/g, ' $1')
      .replace(/^./, s => s.toUpperCase())
      .trim();
  }
}

// ============================================================================
// Factory Function
// ============================================================================

export function generateEventHandler(
  domain: DomainMetadata,
  config: GeneratorConfig
): GeneratedFile | null {
  const generator = new EventHandlerGenerator();
  const context: GeneratorContext = {
    config,
    backend: 'KERNEL',
    allDomains: [domain],
    enums: [],
  };

  return generator.generate(domain, context);
}


/** The types of the entity fields its events' payloads name, in declaration order. */
function payloadFieldTypes(domain: DomainMetadata): string[] {
  return (domain.events ?? []).flatMap((event) => publishedPayloadFields(event, domain).map((f) => f.type));
}
