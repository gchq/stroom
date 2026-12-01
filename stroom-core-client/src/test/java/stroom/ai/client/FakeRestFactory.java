/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.ai.client;

import stroom.dispatch.client.RestErrorHandler;
import stroom.dispatch.client.RestFactory;
import stroom.task.client.TaskMonitorFactory;

import org.fusesource.restygwt.client.DirectRestService;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/// A [RestFactory] for tests that runs each call at once against the resource given, as the server would answer
/// it.
final class FakeRestFactory implements RestFactory {

    private final Object resource;

    /// @param resource Answers the calls, e.g. a Mockito mock of a resource.
    FakeRestFactory(final Object resource) {
        this.resource = resource;
    }

    @Override
    public <T extends DirectRestService> Resource<T> create(final T service) {
        @SuppressWarnings("unchecked") final T answering = (T) resource;
        return new Resource<>() {
            @Override
            public <R> MethodExecutor<T, R> method(final Function<T, R> function) {
                return new Executor<>(() -> function.apply(answering));
            }

            @Override
            public MethodExecutor<T, Void> call(final Consumer<T> consumer) {
                return new Executor<>(() -> {
                    consumer.accept(answering);
                    return null;
                });
            }
        };
    }

    private static final class Executor<T extends DirectRestService, R>
            implements RestFactory.MethodExecutor<T, R>, RestFactory.TaskExecutor<T, R> {

        private final Supplier<R> call;
        private Consumer<R> onSuccess = result -> {
        };

        Executor(final Supplier<R> call) {
            this.call = call;
        }

        @Override
        public RestFactory.TaskExecutor<T, R> taskMonitorFactory(final TaskMonitorFactory taskMonitorFactory) {
            return this;
        }

        @Override
        public RestFactory.TaskExecutor<T, R> taskMonitorFactory(final TaskMonitorFactory taskMonitorFactory,
                                                                 final String taskMessage) {
            return this;
        }

        @Override
        public RestFactory.MethodExecutor<T, R> onSuccess(final Consumer<R> resultConsumer) {
            this.onSuccess = resultConsumer;
            return this;
        }

        @Override
        public RestFactory.MethodExecutor<T, R> onFailure(final RestErrorHandler errorHandler) {
            return this;
        }

        @Override
        public void exec() {
            onSuccess.accept(call.get());
        }
    }
}
