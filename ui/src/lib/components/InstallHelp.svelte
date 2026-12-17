<script lang="ts"></script>

<!-- How to install PeerNexus on another computer: the installers are not signed, so each system asks once. -->
<details class="install-help">
  <summary>How to install on other computers</summary>
  <p class="muted">The installers are not signed with a paid certificate, so each system asks you once before it runs them. Nothing is wrong with the file.</p>
  <ul>
    <li><b>Windows</b> (.exe or .msi): SmartScreen says “Windows protected your PC”. Click <b>More info</b>, then <b>Run anyway</b>.</li>
    <li><b>macOS</b> (.dmg): drag PeerNexus to Applications, then right-click the app and choose <b>Open</b>, then <b>Open</b> (a double click only offers “Move to Bin” the first time). If macOS says the app is damaged, run <code>xattr -dr com.apple.quarantine /Applications/PeerNexus.app</code> and open it again.</li>
    <li><b>Linux</b>: <code>sudo apt install ./peernexus_*.deb</code> or <code>sudo dnf install ./peernexus-*.rpm</code>, or make the AppImage executable and run it. Nothing warns there.</li>
  </ul>
</details>

<style>
  .install-help { margin-top: 10px; }
  .install-help summary { cursor: pointer; font-weight: 600; }
  .install-help ul { margin: 8px 0 0; padding-left: 20px; display: grid; gap: 6px; }
  .install-help p { margin: 8px 0 0; }
</style>
