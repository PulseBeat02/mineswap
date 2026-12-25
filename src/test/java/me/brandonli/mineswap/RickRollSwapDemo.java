/*
 * This file is part of MineSwap, a poor guy's RAM alternative
 * Copyright (C) Brandon Li <https://brandonli.me/>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package me.brandonli.mineswap;

import me.brandonli.mineswap.api.MineSwapClient;
import me.brandonli.mineswap.api.MineSwapMemorySegment;

import javax.sound.sampled.*;
import javax.swing.*;
import java.awt.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@SuppressWarnings("all")
public final class RickRollSwapDemo {

  // MP3 URL for rick roll (fallback to generated melody if unavailable)
  private static final String RICK_ROLL_URL =
          "https://www.myinstants.com/media/sounds/rickroll.mp3";

  // Flag to use generated melody instead of downloading
  private static volatile boolean useGeneratedMelody = false;

  private static final AtomicReference<String> status = new AtomicReference<>("Initializing...");
  private static final AtomicReference<State> state = new AtomicReference<>(State.IDLE);
  private static final AtomicLong audioSize = new AtomicLong(0);
  private static final AtomicLong bytesLoaded = new AtomicLong(0);
  private static final AtomicLong playbackPosition = new AtomicLong(0);
  private static final AtomicLong loadTime = new AtomicLong(0);

  private static volatile MineSwapMemorySegment globalMem;
  private static volatile Clip audioClip;
  private static volatile boolean isPlaying = false;

  private enum State {
    IDLE,
    DOWNLOADING,
    LOADING_TO_SWAP,
    READY,
    PLAYING,
    ERROR
  }

  public static void main(final String[] args) {
    SwingUtilities.invokeLater(RickRollSwapDemo::createAndShowGUI);
  }

  private static void createAndShowGUI() {
    final JFrame frame = new JFrame("MineSwap Rick Roll Player");
    frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
    frame.setSize(700, 450);
    frame.setLocationRelativeTo(null);

    final RickRollPanel panel = new RickRollPanel();
    frame.add(panel);

    final Timer refreshTimer = new Timer(50, e -> panel.repaint());
    refreshTimer.start();

    frame.setVisible(true);

    new Thread(RickRollSwapDemo::loadRickRoll, "RickRollLoader").start();
  }

  private static void loadRickRoll() {
    try {
      byte[] audioData;

      if (useGeneratedMelody) {
        state.set(State.DOWNLOADING);
        status.set("Generating Rick Roll melody...");
        audioData = generateRickRollMelody();
      } else {
        try {
          state.set(State.DOWNLOADING);
          status.set("Downloading Rick Roll...");
          audioData = downloadAudio();
        } catch (final Exception e) {
          System.out.println("Download failed, using generated melody: " + e.getMessage());
          status.set("Download failed, generating melody...");
          audioData = generateRickRollMelody();
          useGeneratedMelody = true;
        }
      }

      audioSize.set(audioData.length);

      state.set(State.LOADING_TO_SWAP);
      status.set("Loading audio into Minecraft swap memory...");

      final long startTime = System.currentTimeMillis();
      final MineSwapClient client = new MineSwapClient("http://localhost:8080");
      final long memorySize = audioData.length + 4096L;

      final MineSwapMemorySegment mem = new MineSwapMemorySegment(client, memorySize, 128);
      globalMem = mem;

      // Load audio data into swap memory in chunks
      final int chunkSize = 4096;
      for (int offset = 0; offset < audioData.length; offset += chunkSize) {
        final int length = Math.min(chunkSize, audioData.length - offset);
        final byte[] chunk = new byte[length];
        System.arraycopy(audioData, offset, chunk, 0, length);
        mem.setBytes(offset, chunk);
        bytesLoaded.set(offset + length);
      }

      mem.flushAll();
      loadTime.set(System.currentTimeMillis() - startTime);
      state.set(State.READY);

    } catch (final Exception e) {
      status.set("Error: " + e.getMessage());
      state.set(State.ERROR);
      e.printStackTrace();
    }
  }

  /**
   * Generates a WAV file containing the "Never Gonna Give You Up" melody.
   * The intro notes: F G A G E C D (repeated pattern from the famous chorus)
   */
  private static byte[] generateRickRollMelody() {
    final int sampleRate = 44100;
    final int durationMs = 8000; // 8 seconds of rick roll
    final int totalSamples = (sampleRate * durationMs) / 1000;

    // Rick Roll melody notes (frequencies in Hz) - "Never gonna give you up" intro
    final double[] notes = {
            349.23, // F4
            392.00, // G4
            440.00, // A4
            392.00, // G4
            329.63, // E4
            261.63, // C4
            293.66, // D4
            0,      // rest
            349.23, // F4
            392.00, // G4
            440.00, // A4
            392.00, // G4
            293.66, // D4
            261.63, // C4
            0,      // rest
            349.23, // F4
            392.00, // G4
            440.00, // A4
            392.00, // G4
            261.63, // C4
            293.66, // D4
            329.63, // E4
            261.63, // C4
    };

    final int samplesPerNote = totalSamples / notes.length;
    final short[] samples = new short[totalSamples];

    for (int i = 0; i < notes.length; i++) {
      final double freq = notes[i];
      final int startSample = i * samplesPerNote;

      for (int j = 0; j < samplesPerNote && (startSample + j) < totalSamples; j++) {
        final int sampleIndex = startSample + j;
        if (freq > 0) {
          // Apply envelope for smoother sound
          final double envelope = Math.min(1.0, Math.min(j / 500.0, (samplesPerNote - j) / 500.0));
          final double time = (double) j / sampleRate;
          final double sample = Math.sin(2.0 * Math.PI * freq * time) * envelope;
          samples[sampleIndex] = (short) (sample * Short.MAX_VALUE * 0.8);
        } else {
          samples[sampleIndex] = 0;
        }
      }
    }

    // Convert to WAV format
    return createWavFile(samples, sampleRate);
  }

  private static byte[] createWavFile(final short[] samples, final int sampleRate) {
    final int dataSize = samples.length * 2;
    final int fileSize = 44 + dataSize;

    final ByteBuffer buffer = ByteBuffer.allocate(fileSize).order(ByteOrder.LITTLE_ENDIAN);

    // RIFF header
    buffer.put("RIFF".getBytes());
    buffer.putInt(fileSize - 8);
    buffer.put("WAVE".getBytes());

    // fmt chunk
    buffer.put("fmt ".getBytes());
    buffer.putInt(16); // chunk size
    buffer.putShort((short) 1); // PCM format
    buffer.putShort((short) 1); // mono
    buffer.putInt(sampleRate);
    buffer.putInt(sampleRate * 2); // byte rate
    buffer.putShort((short) 2); // block align
    buffer.putShort((short) 16); // bits per sample

    // data chunk
    buffer.put("data".getBytes());
    buffer.putInt(dataSize);

    for (final short sample : samples) {
      buffer.putShort(sample);
    }

    return buffer.array();
  }

  private static byte[] downloadAudio() throws Exception {
    final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .build();

    final HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(RICK_ROLL_URL))
            .GET()
            .build();

    final HttpResponse<InputStream> response =
            httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());

    final ByteArrayOutputStream baos = new ByteArrayOutputStream();
    final byte[] buffer = new byte[8192];
    int bytesRead;
    try (final InputStream is = response.body()) {
      while ((bytesRead = is.read(buffer)) != -1) {
        baos.write(buffer, 0, bytesRead);
      }
    }

    return baos.toByteArray();
  }

  private static void playFromSwap() {
    if (globalMem == null || state.get() == State.PLAYING) {
      return;
    }

    new Thread(() -> {
      try {
        state.set(State.PLAYING);
        status.set("Reading audio from Minecraft swap memory...");
        isPlaying = true;

        final int size = (int) audioSize.get();
        final byte[] audioData = globalMem.getBytes(0, size);

        final ByteArrayInputStream bais = new ByteArrayInputStream(audioData);
        final AudioInputStream audioStream = AudioSystem.getAudioInputStream(bais);
        final AudioFormat baseFormat = audioStream.getFormat();

        AudioInputStream playStream;

        // Check if we need to decode (MP3) or can play directly (WAV/PCM)
        if (baseFormat.getEncoding() == AudioFormat.Encoding.PCM_SIGNED
                || baseFormat.getEncoding() == AudioFormat.Encoding.PCM_UNSIGNED) {
          // Already PCM, play directly
          playStream = audioStream;
        } else {
          // Need to decode (MP3, etc.)
          final AudioFormat decodedFormat = new AudioFormat(
                  AudioFormat.Encoding.PCM_SIGNED,
                  baseFormat.getSampleRate(),
                  16,
                  baseFormat.getChannels(),
                  baseFormat.getChannels() * 2,
                  baseFormat.getSampleRate(),
                  false);
          playStream = AudioSystem.getAudioInputStream(decodedFormat, audioStream);
        }

        final DataLine.Info info = new DataLine.Info(Clip.class, playStream.getFormat());
        audioClip = (Clip) AudioSystem.getLine(info);
        audioClip.open(playStream);

        audioClip.addLineListener(event -> {
          if (event.getType() == LineEvent.Type.STOP) {
            isPlaying = false;
            state.set(State.READY);
            playbackPosition.set(0);
          }
        });

        audioClip.start();

        while (isPlaying && audioClip.isRunning()) {
          playbackPosition.set(audioClip.getMicrosecondPosition());
          Thread.sleep(50);
        }

      } catch (final Exception e) {
        status.set("Playback error: " + e.getMessage());
        state.set(State.ERROR);
        isPlaying = false;
        e.printStackTrace();
      }
    }, "AudioPlayback").start();
  }

  private static void stopPlayback() {
    if (audioClip != null && audioClip.isRunning()) {
      audioClip.stop();
      isPlaying = false;
    }
  }

  private static class RickRollPanel extends JPanel {

    private static final Color BG_COLOR = new Color(25, 25, 35);
    private static final Color ACCENT_COLOR = new Color(255, 100, 100);
    private static final Color TEXT_COLOR = new Color(220, 220, 240);
    private static final Color SUCCESS_COLOR = new Color(100, 255, 150);
    private static final Color PROGRESS_BG = new Color(50, 50, 60);
    private static final Color PROGRESS_FG = new Color(255, 120, 80);

    private final JButton playButton;
    private final JButton stopButton;

    RickRollPanel() {
      setBackground(BG_COLOR);
      setLayout(null);

      playButton = new JButton("Play");
      playButton.setBounds(250, 320, 90, 35);
      playButton.setBackground(new Color(80, 180, 80));
      playButton.setForeground(Color.WHITE);
      playButton.setFocusPainted(false);
      playButton.addActionListener(e -> playFromSwap());
      add(playButton);

      stopButton = new JButton("Stop");
      stopButton.setBounds(360, 320, 90, 35);
      stopButton.setBackground(new Color(180, 80, 80));
      stopButton.setForeground(Color.WHITE);
      stopButton.setFocusPainted(false);
      stopButton.addActionListener(e -> stopPlayback());
      add(stopButton);
    }

    @Override
    protected void paintComponent(final Graphics g) {
      super.paintComponent(g);
      final Graphics2D g2 = (Graphics2D) g;
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g2.setRenderingHint(
              RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);

      final int width = getWidth();

      drawHeader(g2, width);
      drawStatus(g2, width);
      drawProgress(g2, width);
      drawStats(g2, width);
      drawVisualization(g2, width);

      final State currentState = state.get();
      playButton.setEnabled(currentState == State.READY);
      stopButton.setEnabled(currentState == State.PLAYING);
    }

    private void drawHeader(final Graphics2D g2, final int width) {
      g2.setFont(new Font("SansSerif", Font.BOLD, 28));
      g2.setColor(ACCENT_COLOR);
      final String title = "Rick Roll";
      final FontMetrics fm = g2.getFontMetrics();
      g2.drawString(title, (width - fm.stringWidth(title)) / 2, 45);

      g2.setFont(new Font("SansSerif", Font.PLAIN, 14));
      g2.setColor(new Color(150, 150, 170));
    }

    private void drawStatus(final Graphics2D g2, final int width) {
      g2.setFont(new Font("SansSerif", Font.BOLD, 16));

      final State currentState = state.get();
      if (currentState == State.PLAYING) {
        g2.setColor(SUCCESS_COLOR);
      } else if (currentState == State.ERROR) {
        g2.setColor(ACCENT_COLOR);
      } else {
        g2.setColor(TEXT_COLOR);
      }

      final String statusText = status.get();
      final FontMetrics fm = g2.getFontMetrics();
      g2.drawString(statusText, (width - fm.stringWidth(statusText)) / 2, 110);
    }

    private void drawProgress(final Graphics2D g2, final int width) {
      final int barX = 60;
      final int barY = 140;
      final int barWidth = width - 120;
      final int barHeight = 20;

      g2.setColor(PROGRESS_BG);
      g2.fillRoundRect(barX, barY, barWidth, barHeight, 10, 10);

      final State currentState = state.get();
      double pct = 0;

      if (currentState == State.DOWNLOADING || currentState == State.LOADING_TO_SWAP) {
        final long size = audioSize.get();
        final long loaded = bytesLoaded.get();
        pct = size > 0 ? (loaded * 1.0) / size : 0.5;
      } else if (currentState == State.PLAYING && audioClip != null) {
        final long total = audioClip.getMicrosecondLength();
        final long pos = playbackPosition.get();
        pct = total > 0 ? (pos * 1.0) / total : 0;
      } else if (currentState == State.READY) {
        pct = 1.0;
      }

      final int filledWidth = (int) (barWidth * pct);
      if (filledWidth > 0) {
        final GradientPaint gradient = new GradientPaint(
                barX, barY, PROGRESS_FG, barX + barWidth, barY, new Color(255, 180, 100));
        g2.setPaint(gradient);
        g2.fillRoundRect(barX, barY, filledWidth, barHeight, 10, 10);
      }
    }

    private void drawStats(final Graphics2D g2, final int width) {
      g2.setFont(new Font("Monospaced", Font.PLAIN, 13));
      g2.setColor(new Color(180, 180, 200));

      final int y = 190;
      final int leftX = 60;
      final int rightX = width / 2 + 20;

      final long size = audioSize.get();

      final long loadTimeMs = loadTime.get();

      if (state.get() == State.PLAYING && audioClip != null) {
        final long posMs = playbackPosition.get() / 1000;
        final long totalMs = audioClip.getMicrosecondLength() / 1000;
        g2.drawString(
                String.format("Position: %d:%02d / %d:%02d",
                        posMs / 60000, (posMs / 1000) % 60,
                        totalMs / 60000, (totalMs / 1000) % 60),
                leftX, y + 25);
      }
    }

    private void drawVisualization(final Graphics2D g2, final int width) {
      final int vizX = 60;
      final int vizY = 230;
      final int vizWidth = width - 120;
      final int vizHeight = 70;

      g2.setColor(new Color(35, 35, 50));
      g2.fillRoundRect(vizX, vizY, vizWidth, vizHeight, 10, 10);

      if (state.get() == State.PLAYING) {
        // Draw animated waveform
        g2.setColor(PROGRESS_FG);
        final long time = System.currentTimeMillis();
        final int bars = 40;
        final int barWidth = (vizWidth - 20) / bars;

        for (int i = 0; i < bars; i++) {
          final double phase = (time / 100.0 + i * 0.5) % (2 * Math.PI);
          final int barHeight = (int) (10 + Math.abs(Math.sin(phase) * (vizHeight - 30)));
          final int x = vizX + 10 + i * barWidth;
          final int y = vizY + (vizHeight - barHeight) / 2;

          final float hue = (float) (0.05 + 0.1 * Math.sin(phase));
          g2.setColor(Color.getHSBColor(hue, 0.8f, 0.9f));
          g2.fillRoundRect(x, y, barWidth - 2, barHeight, 3, 3);
        }
      } else {
        g2.setColor(new Color(80, 80, 100));
        g2.setFont(new Font("SansSerif", Font.ITALIC, 14));
        final String text = state.get() == State.READY
                ? "Ready to rick roll!"
                : "Loading...";
        final FontMetrics fm = g2.getFontMetrics();
        g2.drawString(text, vizX + (vizWidth - fm.stringWidth(text)) / 2, vizY + vizHeight / 2 + 5);
      }
    }
  }
}
