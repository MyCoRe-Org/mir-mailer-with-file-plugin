/*
 * This file is part of ***  M y C o R e  ***
 * See http://www.mycore.de/ for details.
 *
 * MyCoRe is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * MyCoRe is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with MyCoRe.  If not, see <http://www.gnu.org/licenses/>.
 */

window.addEventListener('load', function () {
  // fill the form from url parameters, restore the submitted form fields after a failed submission
  const urlParams = new URLSearchParams(window.location.search);
  const restore = urlParams.get('restore');
  const filledNames = new Set();
  document.querySelectorAll('form[action*="MIRMailerWithFile"]').forEach(form => {
    const elementsByName = new Map();
    Array.from(form.elements).forEach(element => {
      if (element.name && !['file', 'submit', 'button', 'reset'].includes(element.type)) {
        if (!elementsByName.has(element.name)) {
          elementsByName.set(element.name, []);
        }
        elementsByName.get(element.name).push(element);
      }
    });
    elementsByName.forEach((elements, name) => {
      const values = urlParams.getAll(name);
      if (values.length === 0 && restore !== 'complete') {
        return;
      }
      filledNames.add(name);
      let index = 0;
      elements.forEach(element => {
        if (element.type === 'checkbox' || element.type === 'radio') {
          element.checked = values.includes(element.value);
        } else if (element.type === 'select-multiple') {
          Array.from(element.options).forEach(option => {
            option.selected = values.includes(option.value);
          });
        } else if (index < values.length) {
          element.value = values[index++];
        }
      });
    });
    if (restore === 'truncated') {
      form.querySelectorAll('[data-mwf-truncated]').forEach(hint => hint.classList.remove('d-none'));
    }
  });
  if (filledNames.size > 0 || urlParams.has('restore')) {
    urlParams.delete('restore');
    filledNames.forEach(name => urlParams.delete(name));
    const query = urlParams.toString();
    window.history.replaceState(window.history.state, '',
      window.location.pathname + (query ? '?' + query : '') + window.location.hash);
  }

  // Fetch all the forms we want to apply custom Bootstrap validation styles to
  let forms = document.getElementsByClassName('needs-validation');
  // Loop over them and prevent submission
  let validation = Array.prototype.filter.call(forms, function (form) {
    form.addEventListener('submit', function (event) {
      if (form.checkValidity() === false) {
        event.preventDefault();
        event.stopPropagation();
      }
      form.classList.add('was-validated');
    }, false);
  });
}, false);
