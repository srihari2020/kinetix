import React, { useEffect, useRef } from 'react';
import anime from 'animejs';
import { FaWindows, FaAndroid, FaGithub, FaBolt, FaGamepad, FaPaintBrush, FaCheckCircle } from 'react-icons/fa';
import './index.css';

const ANDROID_DOWNLOAD_URL = 'https://github.com/srihari2020/kinetix/releases/latest/download/Kinetix-Android.apk';
const WINDOWS_DOWNLOAD_URL = 'https://github.com/srihari2020/kinetix/releases/latest/download/Kinetix-Windows.zip';

export default function App() {
  const svgRef = useRef(null);

  useEffect(() => {
    anime({
      targets: '.svg-float',
      translateY: ['-15px', '15px'],
      direction: 'alternate',
      loop: true,
      easing: 'easeInOutSine',
      duration: 2000
    });

    anime({
      targets: '.visualizer-glow',
      opacity: [0.3, 0.8],
      scale: [0.9, 1.1],
      direction: 'alternate',
      loop: true,
      easing: 'easeInOutSine',
      duration: 1500
    });
  }, []);

  return (
    <>
      <nav>
        <div className="container nav-content">
          <div className="logo text-gradient">KINETIX <span className="version-pill">v2.0.0</span></div>
          <div className="nav-links">
            <a href="#features">Features</a>
            <a href="#changelog">What&apos;s New</a>
            <a href="#download">Download</a>
            <a href="https://github.com/srihari2020/kinetix" target="_blank" rel="noreferrer">GitHub</a>
          </div>
        </div>
      </nav>

      <main>
        {/* HERO */}
        <section className="hero">
          <div className="hero-bg-glow" />
          <div className="container hero-grid">

            <div className="hero-content">
              <div className="release-tag">Release v2.0.0 · 100% Offline LAN &amp; Hotspot</div>
              <h1><span className="text-gradient">Ultimate</span> Virtual Controller</h1>
              <p>Transform your Android device into a 240Hz ultra-low-latency PC Xbox 360 gamepad over local Wi-Fi or direct Mobile Hotspot.</p>
              <div className="hero-actions">
                <a href={WINDOWS_DOWNLOAD_URL} target="_blank" rel="noreferrer" className="btn-neon">
                  <FaWindows size={20} /> Download Windows (v2.0.0)
                </a>
                <a href={ANDROID_DOWNLOAD_URL} target="_blank" rel="noreferrer" className="btn-outline">
                  <FaAndroid size={20} /> Download Android APK
                </a>
              </div>
            </div>

            <div className="hero-visualizer">
              <svg className="svg-float" viewBox="0 0 800 500" ref={svgRef}>
                <defs>
                  <filter id="glow">
                    <feGaussianBlur stdDeviation="8" result="coloredBlur" />
                    <feMerge>
                      <feMergeNode in="coloredBlur" />
                      <feMergeNode in="SourceGraphic" />
                    </feMerge>
                  </filter>
                </defs>
                <path d="M 150 50 L 650 50 C 750 50 800 150 800 250 C 800 450 650 450 600 350 L 500 250 L 300 250 L 200 350 C 150 450 0 450 0 250 C 0 150 50 50 150 50 Z"
                  fill="rgba(255,255,255,0.03)" stroke="rgba(255,255,255,0.1)" strokeWidth="2" style={{ backdropFilter: 'blur(10px)' }} />

                <circle cx="200" cy="180" r="45" fill="var(--accent-neon)" className="visualizer-glow" filter="url(#glow)" />
                <circle cx="600" cy="280" r="45" fill="var(--accent-neon)" className="visualizer-glow" filter="url(#glow)" />

                <g fill="rgba(255,255,255,0.2)">
                  <rect x="250" y="270" width="80" height="20" rx="4" />
                  <rect x="280" y="240" width="20" height="80" rx="4" />
                </g>
                <g fill="rgba(255,255,255,0.2)" transform="translate(600, 150)">
                  <circle cx="0" cy="-35" r="15" />
                  <circle cx="-35" cy="0" r="15" />
                  <circle cx="35" cy="0" r="15" />
                  <circle cx="0" cy="35" r="15" />
                </g>
              </svg>
            </div>

          </div>
        </section>

        {/* FEATURES */}
        <section id="features" className="features-section">
          <div className="container">
            <h2 className="section-title">Why Kinetix?</h2>
            <div className="features-grid">

              <div className="glass-panel feature-card">
                <FaBolt className="feature-icon" />
                <h3>240Hz Offline UDP</h3>
                <p>Binary UDP packets with 1-byte sequence checking and zero internet dependencies deliver ~4.16ms input sync over LAN or Mobile Hotspot.</p>
              </div>

              <div className="glass-panel feature-card">
                <FaPaintBrush className="feature-icon" />
                <h3>Console Landscape UI</h3>
                <p>Immersive matte-dark landscape layout with 8-way multi-touch D-pad, live latency HUD, quick settings, and custom drag-and-resize editor.</p>
              </div>

              <div className="glass-panel feature-card">
                <FaGamepad className="feature-icon" />
                <h3>ViGEmBus Rumble</h3>
                <p>Native Xbox 360 emulation with real-time dual-motor force feedback streamed over UDP directly to Android haptics.</p>
              </div>

            </div>
          </div>
        </section>

        {/* CHANGELOG */}
        <section id="changelog" className="features-section changelog-section">
          <div className="container">
            <h2 className="section-title">What&apos;s New in v2.0.0</h2>
            <div className="glass-panel changelog-card">
              <div className="changelog-header">
                <span className="version-pill">v2.0.0</span>
                <span className="changelog-subtitle">Ultra-Low-Latency Offline Release</span>
              </div>
              <ul className="changelog-list">
                <li><FaCheckCircle className="changelog-icon" /> <strong>240Hz Offline UDP:</strong> Raw 17-byte binary UDP packets with sequence checks, non-blocking Python receiver, and zero internet requirement.</li>
                <li><FaCheckCircle className="changelog-icon" /> <strong>8-Way D-Pad Fix:</strong> Multi-touch Android D-pad with zero dead-zone gaps and explicit XInput press/release bitmask handling.</li>
                <li><FaCheckCircle className="changelog-icon" /> <strong>ViGEmBus Rumble:</strong> Real-time large/small motor force-feedback callbacks streamed via UDP to Android VibratorManager haptics.</li>
                <li><FaCheckCircle className="changelog-icon" /> <strong>New Landscape UI:</strong> Sleek dark-mode controller layout, live RTT latency &amp; polling-rate HUD, and quick settings overlay.</li>
              </ul>
            </div>
          </div>
        </section>

        {/* DOWNLOAD */}
        <section id="download" className="features-section" style={{ background: 'rgba(255,255,255,0.02)' }}>
          <div className="container" style={{ textAlign: 'center' }}>
            <h2 className="section-title">Start Playing <span className="version-pill" style={{ verticalAlign: 'middle' }}>v2.0.0</span></h2>
            <div style={{ display: 'flex', gap: '2rem', justifyContent: 'center', flexWrap: 'wrap' }}>

              <div className="glass-panel" style={{ flex: '1', minWidth: '300px', maxWidth: '400px' }}>
                <FaWindows size={48} style={{ marginBottom: '1.5rem', opacity: 0.8 }} />
                <h3 style={{ marginBottom: '1rem' }}>Windows Server (v2.0.0)</h3>
                <p style={{ color: 'var(--text-muted)', marginBottom: '2rem' }}>Standalone Windows server executable with ViGEmBus 240Hz UDP and offline LAN/Hotspot pairing.</p>
                <a href={WINDOWS_DOWNLOAD_URL} target="_blank" rel="noreferrer" className="btn-neon" style={{ width: '100%', justifyContent: 'center' }}>Download Kinetix-Windows.zip</a>
              </div>

              <div className="glass-panel" style={{ flex: '1', minWidth: '300px', maxWidth: '400px' }}>
                <FaAndroid size={48} style={{ marginBottom: '1.5rem', opacity: 0.8 }} />
                <h3 style={{ marginBottom: '1rem' }}>Android App (v2.0.0)</h3>
                <p style={{ color: 'var(--text-muted)', marginBottom: '2rem' }}>Immersive 240Hz controller client with 8-way D-pad, live HUD, and ViGEm rumble haptics.</p>
                <a href={ANDROID_DOWNLOAD_URL} target="_blank" rel="noreferrer" className="btn-outline" style={{ width: '100%', justifyContent: 'center' }}>Download Kinetix-Android.apk</a>
              </div>

            </div>
          </div>
        </section>

      </main>

      <footer style={{ padding: '3rem 0', textAlign: 'center', color: 'var(--text-muted)', borderTop: '1px solid var(--glass-border)' }}>
        <p>Kinetix v2.0.0 · Open Source Virtual Controller</p>
        <a href="https://github.com/srihari2020/kinetix" style={{ color: 'var(--text-main)', marginTop: '1rem', display: 'inline-block' }}><FaGithub size={24} /></a>
      </footer>
    </>
  );
}
