package edu.iu.uits.lms.coursesetupwizard.config;

/*-
 * #%L
 * course-setup-wizard
 * %%
 * Copyright (C) 2022 - 2026 Indiana University
 * %%
 * Redistribution and use in source and binary forms, with or without modification,
 * are permitted provided that the following conditions are met:
 * 
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 * 
 * 3. Neither the name of the Indiana University nor the names of its contributors
 *    may be used to endorse or promote products derived from this software without
 *    specific prior written permission.
 * 
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED.
 * IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT,
 * INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING,
 * BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
 * DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE
 * OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED
 * OF THE POSSIBILITY OF SUCH DAMAGE.
 * #L%
 */

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class RedisConnectionConfigTest {

   @Test
   void replacesConnectionThatStopsResponding() throws IOException {
      try (FakeRedis redis = new FakeRedis()) {
         new ApplicationContextRunner()
               .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
               .withUserConfiguration(RedisConnectionConfig.class)
               .withPropertyValues("spring.profiles.active=redis-session", "spring.data.redis.host=127.0.0.1",
                     "spring.data.redis.port=" + redis.port(), "spring.data.redis.timeout=1s")
               .run(context -> {
                  StringRedisTemplate template = context.getBean(StringRedisTemplate.class);
                  assertEquals("value", template.opsForValue().get("key"));

                  redis.stopResponding();

                  assertEquals("value", template.opsForValue().get("key"));
               });
      }
   }

   /** Just enough of Redis to answer a GET, whose connections can stop responding while staying open. */
   private static class FakeRedis implements AutoCloseable {

      private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
      private volatile int connections;
      private volatile int silentConnections;

      FakeRedis() throws IOException {
         Thread.ofVirtual().start(() -> {
            try {
               while (true) {
                  Socket socket = server.accept();
                  int number = ++connections;
                  Thread.ofVirtual().start(() -> respond(socket, number));
               }
            } catch (IOException e) {
               // closed at the end of the test
            }
         });
      }

      int port() {
         return server.getLocalPort();
      }

      /** The connections made so far go silent. New ones work. */
      void stopResponding() {
         silentConnections = connections;
      }

      private void respond(Socket socket, int number) {
         try (socket; BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()))) {
            String line;
            while ((line = in.readLine()) != null) {
               // A command is "*<number of arguments>", then a length line and a value line for each argument
               int arguments = Integer.parseInt(line.substring(1));
               String command = null;
               for (int i = 0; i < arguments; i++) {
                  in.readLine();
                  String argument = in.readLine();
                  command = command == null ? argument.toUpperCase(Locale.ROOT) : command;
               }
               String response = switch (command) {
                  case "HELLO" -> "-ERR unknown command";
                  case "PING" -> "+PONG";
                  case "GET" -> "$5\r\nvalue";
                  default -> "+OK";
               };
               if (number > silentConnections) {
                  socket.getOutputStream().write((response + "\r\n").getBytes());
               }
            }
         } catch (IOException e) {
            // the client closed the connection
         }
      }

      @Override
      public void close() throws IOException {
         server.close();
      }
   }
}
